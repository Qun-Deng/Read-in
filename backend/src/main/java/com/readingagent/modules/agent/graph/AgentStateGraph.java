package com.readingagent.modules.agent.graph;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Lightweight, type-safe directed StateGraph engine with deterministic conditional routing,
 * cycle protection, per-node timing and live step callbacks.
 *
 * @deprecated Frozen for the legacy AssistantSkill, not a new reading agent execution path.
 */
@Deprecated
public final class AgentStateGraph<S> {
    public static final String END = "__END__";
    static final int DEFAULT_MAX_TRANSITIONS = 20;

    public record ExecutionResult<S>(S state, List<StepTrace> steps, long totalDurationMs) {
    }

    private final String entryNode;
    private final Map<String, GraphNode<S>> nodes;
    private final Map<String, Function<S, String>> routers;
    private final int maxTransitions;

    private AgentStateGraph(
            String entryNode,
            Map<String, GraphNode<S>> nodes,
            Map<String, Function<S, String>> routers,
            int maxTransitions) {
        this.entryNode = entryNode;
        this.nodes = Map.copyOf(nodes);
        this.routers = Map.copyOf(routers);
        this.maxTransitions = maxTransitions;
    }

    public static <S> Builder<S> builder() {
        return new Builder<>();
    }

    public ExecutionResult<S> run(S state) {
        return run(state, StepListener.noop());
    }

    public ExecutionResult<S> run(S state, StepListener listener) {
        Objects.requireNonNull(state, "state must not be null");
        StepListener effectiveListener = listener == null ? StepListener.noop() : listener;
        List<StepTrace> traces = new ArrayList<>();
        long runStart = System.nanoTime();
        String current = entryNode;
        int transitions = 0;

        while (!END.equals(current)) {
            if (transitions >= maxTransitions) {
                throw new IllegalStateException(
                        "StateGraph exceeded max transitions (%d) at node '%s'".formatted(maxTransitions, current));
            }
            GraphNode<S> node = nodes.get(current);
            if (node == null) {
                throw new IllegalStateException("Unknown StateGraph node: " + current);
            }
            long nodeStart = System.nanoTime();
            String summary = node.execute(state);
            long durationMs = Math.max(0L, (System.nanoTime() - nodeStart) / 1_000_000L);
            StepTrace trace = new StepTrace(
                    transitions,
                    current,
                    summary == null || summary.isBlank() ? current : summary,
                    durationMs);
            traces.add(trace);
            effectiveListener.onStep(trace);
            transitions++;

            Function<S, String> router = routers.get(current);
            if (router == null) {
                current = END;
            } else {
                String next = router.apply(state);
                current = (next == null || next.isBlank()) ? END : next;
            }
        }

        long totalMs = Math.max(0L, (System.nanoTime() - runStart) / 1_000_000L);
        return new ExecutionResult<>(state, List.copyOf(traces), totalMs);
    }

    public static final class Builder<S> {
        private final Map<String, GraphNode<S>> nodes = new LinkedHashMap<>();
        private final Map<String, Function<S, String>> routers = new LinkedHashMap<>();
        private final Map<String, String> staticEdges = new LinkedHashMap<>();
        private String entryNode;
        private int maxTransitions = DEFAULT_MAX_TRANSITIONS;

        public Builder<S> node(String name, GraphNode<S> node) {
            if (name == null || name.isBlank() || END.equals(name)) {
                throw new IllegalArgumentException("Invalid node name: " + name);
            }
            Objects.requireNonNull(node, "node must not be null");
            nodes.put(name, node);
            return this;
        }

        public Builder<S> entry(String name) {
            this.entryNode = name;
            return this;
        }

        public Builder<S> edge(String from, String to) {
            Objects.requireNonNull(from, "from must not be null");
            Objects.requireNonNull(to, "to must not be null");
            staticEdges.put(from, to);
            routers.put(from, state -> to);
            return this;
        }

        public Builder<S> conditionalEdge(String from, Function<S, String> router) {
            Objects.requireNonNull(from, "from must not be null");
            Objects.requireNonNull(router, "router must not be null");
            staticEdges.remove(from);
            routers.put(from, router);
            return this;
        }

        public Builder<S> maxTransitions(int maxTransitions) {
            if (maxTransitions < 1) {
                throw new IllegalArgumentException("maxTransitions must be >= 1");
            }
            this.maxTransitions = maxTransitions;
            return this;
        }

        public AgentStateGraph<S> build() {
            if (entryNode == null || !nodes.containsKey(entryNode)) {
                throw new IllegalStateException("Entry node not registered: " + entryNode);
            }
            for (Map.Entry<String, String> edge : staticEdges.entrySet()) {
                if (!nodes.containsKey(edge.getKey())) {
                    throw new IllegalStateException("Edge source not registered: " + edge.getKey());
                }
                if (!END.equals(edge.getValue()) && !nodes.containsKey(edge.getValue())) {
                    throw new IllegalStateException("Edge target not registered: " + edge.getValue());
                }
            }
            for (String source : routers.keySet()) {
                if (!nodes.containsKey(source)) {
                    throw new IllegalStateException("Conditional edge source not registered: " + source);
                }
            }
            return new AgentStateGraph<>(entryNode, nodes, routers, maxTransitions);
        }
    }
}
