package com.readingagent.modules.graph.query;

import java.util.List;

/** pendingSources: notes and reflections not indexed yet, so the client can say the graph is still growing. */
public record GraphVO(
        List<GraphNode> nodes,
        List<GraphEdge> edges,
        boolean truncated,
        long pendingSources,
        List<GraphCommunityVO> communities) {

    public GraphVO(List<GraphNode> nodes, List<GraphEdge> edges, boolean truncated, long pendingSources) {
        this(nodes, edges, truncated, pendingSources, List.of());
    }

    public GraphVO {
        nodes = nodes == null ? List.of() : List.copyOf(nodes);
        edges = edges == null ? List.of() : List.copyOf(edges);
        communities = communities == null ? List.of() : List.copyOf(communities);
    }
}
