package com.readingagent.modules.graph.community;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Deterministic weighted Louvain modularity-optimization community detector (Blondel et al., 2008).
 * Operates in-memory on a user's concept affinity graph (co-occurrence + knowledge_links + vector similarity)
 * with zero external graph-database dependencies.
 */
public final class LouvainCommunityDetector {
    private static final int MAX_LOCAL_PASSES = 30;
    private static final int MAX_LEVELS = 8;
    private static final double EPSILON = 1e-9;

    public record WeightedEdge(long sourceId, long targetId, double weight) {
    }

    public record DetectedCommunity(int index, List<Long> memberIds, Map<Long, Double> centrality) {
    }

    public record DetectionResult(List<DetectedCommunity> communities, double modularity) {
    }

    private final double resolution;

    public LouvainCommunityDetector() {
        this(1.0);
    }

    public LouvainCommunityDetector(double resolution) {
        if (resolution <= 0) {
            throw new IllegalArgumentException("resolution must be > 0");
        }
        this.resolution = resolution;
    }

    public DetectionResult detect(Collection<Long> nodeIds, Collection<WeightedEdge> edges) {
        if (nodeIds == null || nodeIds.isEmpty()) {
            return new DetectionResult(List.of(), 0.0);
        }
        List<Long> sortedIds = new ArrayList<>(new TreeSet<>(nodeIds));
        int n = sortedIds.size();
        Map<Long, Integer> idToIndex = new HashMap<>(n * 2);
        for (int i = 0; i < n; i++) {
            idToIndex.put(sortedIds.get(i), i);
        }

        // Build base undirected adjacency map (self-loops stored as 2 * w_self in adj[i].get(i)).
        List<Map<Integer, Double>> baseAdj = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            baseAdj.add(new LinkedHashMap<>());
        }
        if (edges != null) {
            for (WeightedEdge edge : edges) {
                if (edge == null || edge.weight() <= 0 || !Double.isFinite(edge.weight())) {
                    continue;
                }
                Integer u = idToIndex.get(edge.sourceId());
                Integer v = idToIndex.get(edge.targetId());
                if (u == null || v == null || u.equals(v)) {
                    continue;
                }
                baseAdj.get(u).merge(v, edge.weight(), Double::sum);
                baseAdj.get(v).merge(u, edge.weight(), Double::sum);
            }
        }

        double[] baseDegree = new double[n];
        double twoM = 0.0;
        for (int i = 0; i < n; i++) {
            double deg = 0.0;
            for (double w : baseAdj.get(i).values()) {
                deg += w;
            }
            baseDegree[i] = deg;
            twoM += deg;
        }

        if (twoM <= EPSILON) {
            List<DetectedCommunity> singletons = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                long id = sortedIds.get(i);
                singletons.add(new DetectedCommunity(i, List.of(id), Map.of(id, 0.0)));
            }
            return new DetectionResult(singletons, 0.0);
        }

        // Track original-node -> current super-node assignment across hierarchy levels.
        int[] membership = new int[n];
        for (int i = 0; i < n; i++) {
            membership[i] = i;
        }

        List<Map<Integer, Double>> adj = baseAdj;
        double[] selfLoops = new double[n];
        for (int level = 0; level < MAX_LEVELS; level++) {
            int size = adj.size();
            int[] localComm = runLocalMoving(adj, selfLoops, twoM);
            int[] renumbered = renumber(localComm);
            int nextSize = maxOf(renumbered) + 1;

            // Project super-node communities back to original nodes.
            for (int i = 0; i < n; i++) {
                membership[i] = renumbered[membership[i]];
            }
            if (nextSize >= size) {
                break;
            }

            // Phase 2: aggregate into coarse super-graph.
            List<Map<Integer, Double>> coarseAdj = new ArrayList<>(nextSize);
            double[] coarseSelf = new double[nextSize];
            for (int c = 0; c < nextSize; c++) {
                coarseAdj.add(new LinkedHashMap<>());
            }
            for (int u = 0; u < size; u++) {
                int cu = renumbered[u];
                coarseSelf[cu] += selfLoops[u];
                for (Map.Entry<Integer, Double> entry : adj.get(u).entrySet()) {
                    int v = entry.getKey();
                    double w = entry.getValue();
                    int cv = renumbered[v];
                    if (cu == cv) {
                        // Each undirected edge (u, v) is visited twice (u->v and v->u), matching 2 * w_internal.
                        coarseSelf[cu] += w;
                    } else {
                        coarseAdj.get(cu).merge(cv, w, Double::sum);
                    }
                }
            }
            adj = coarseAdj;
            selfLoops = coarseSelf;
        }

        double modularity = computeModularity(baseAdj, baseDegree, membership, twoM);

        // Group original node IDs by community.
        Map<Integer, List<Integer>> groups = new TreeMap<>();
        for (int i = 0; i < n; i++) {
            groups.computeIfAbsent(membership[i], ignored -> new ArrayList<>()).add(i);
        }

        List<List<Integer>> orderedGroups = new ArrayList<>(groups.values());
        orderedGroups.sort(Comparator.<List<Integer>>comparingInt(List::size).reversed()
                .thenComparingLong(g -> sortedIds.get(g.getFirst())));

        List<DetectedCommunity> result = new ArrayList<>(orderedGroups.size());
        for (int idx = 0; idx < orderedGroups.size(); idx++) {
            List<Integer> group = orderedGroups.get(idx);
            Map<Long, Double> centrality = new LinkedHashMap<>();
            for (int nodeIndex : group) {
                int comm = membership[nodeIndex];
                double internal = 0.0;
                for (Map.Entry<Integer, Double> e : baseAdj.get(nodeIndex).entrySet()) {
                    if (membership[e.getKey()] == comm) {
                        internal += e.getValue();
                    }
                }
                double score = internal + 0.2 * baseDegree[nodeIndex];
                centrality.put(sortedIds.get(nodeIndex), Math.round(score * 10000.0) / 10000.0);
            }
            List<Long> members = group.stream()
                    .map(sortedIds::get)
                    .sorted(Comparator.<Long>comparingDouble(id -> centrality.getOrDefault(id, 0.0)).reversed()
                            .thenComparingLong(Long::longValue))
                    .toList();
            result.add(new DetectedCommunity(idx, members, Map.copyOf(centrality)));
        }

        return new DetectionResult(List.copyOf(result), Math.round(modularity * 10000.0) / 10000.0);
    }

    private int[] runLocalMoving(List<Map<Integer, Double>> adj, double[] selfLoops, double twoM) {
        int size = adj.size();
        int[] comm = new int[size];
        double[] nodeDeg = new double[size];
        double[] sigmaTot = new double[size];
        for (int i = 0; i < size; i++) {
            comm[i] = i;
            double deg = selfLoops[i];
            for (double w : adj.get(i).values()) {
                deg += w;
            }
            nodeDeg[i] = deg;
            sigmaTot[i] = deg;
        }

        double m = twoM / 2.0;
        for (int pass = 0; pass < MAX_LOCAL_PASSES; pass++) {
            boolean movedAny = false;
            for (int i = 0; i < size; i++) {
                int currentComm = comm[i];
                double ki = nodeDeg[i];
                if (ki <= EPSILON) {
                    continue;
                }

                // Aggregate edge weights from i to each neighboring community.
                Map<Integer, Double> neighborCommWeights = new TreeMap<>();
                for (Map.Entry<Integer, Double> e : adj.get(i).entrySet()) {
                    int targetComm = comm[e.getKey()];
                    neighborCommWeights.merge(targetComm, e.getValue(), Double::sum);
                }
                if (neighborCommWeights.isEmpty()) {
                    continue;
                }

                // Temporarily remove i from currentComm.
                sigmaTot[currentComm] -= ki;
                double currentWeight = neighborCommWeights.getOrDefault(currentComm, 0.0);
                double bestGain = 2.0 * currentWeight - resolution * (sigmaTot[currentComm] * ki) / m;
                int bestComm = currentComm;

                for (Map.Entry<Integer, Double> candidate : neighborCommWeights.entrySet()) {
                    int c = candidate.getKey();
                    if (c == currentComm) {
                        continue;
                    }
                    double gain = 2.0 * candidate.getValue() - resolution * (sigmaTot[c] * ki) / m;
                    if (gain > bestGain + EPSILON) {
                        bestGain = gain;
                        bestComm = c;
                    }
                }

                // Re-insert i into bestComm.
                comm[i] = bestComm;
                sigmaTot[bestComm] += ki;
                if (bestComm != currentComm) {
                    movedAny = true;
                }
            }
            if (!movedAny) {
                break;
            }
        }
        return comm;
    }

    private double computeModularity(
            List<Map<Integer, Double>> baseAdj,
            double[] baseDegree,
            int[] membership,
            double twoM) {
        Map<Integer, Double> sigmaIn = new HashMap<>();
        Map<Integer, Double> sigmaTot = new HashMap<>();
        for (int u = 0; u < baseAdj.size(); u++) {
            int cu = membership[u];
            sigmaTot.merge(cu, baseDegree[u], Double::sum);
            for (Map.Entry<Integer, Double> e : baseAdj.get(u).entrySet()) {
                if (membership[e.getKey()] == cu) {
                    sigmaIn.merge(cu, e.getValue(), Double::sum);
                }
            }
        }
        double q = 0.0;
        for (Map.Entry<Integer, Double> entry : sigmaTot.entrySet()) {
            int c = entry.getKey();
            double tot = entry.getValue();
            double in = sigmaIn.getOrDefault(c, 0.0);
            q += (in / twoM) - resolution * Math.pow(tot / twoM, 2);
        }
        return q;
    }

    private static int[] renumber(int[] comm) {
        Map<Integer, Integer> map = new LinkedHashMap<>();
        int[] out = new int[comm.length];
        int next = 0;
        for (int i = 0; i < comm.length; i++) {
            Integer mapped = map.get(comm[i]);
            if (mapped == null) {
                mapped = next++;
                map.put(comm[i], mapped);
            }
            out[i] = mapped;
        }
        return out;
    }

    private static int maxOf(int[] arr) {
        int max = 0;
        for (int v : arr) {
            if (v > max) {
                max = v;
            }
        }
        return max;
    }
}
