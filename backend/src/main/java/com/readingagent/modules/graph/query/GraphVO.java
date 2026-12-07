package com.readingagent.modules.graph.query;

import java.util.List;

/** pendingSources: notes and reflections not indexed yet, so the client can say the graph is still growing. */
public record GraphVO(List<GraphNode> nodes, List<GraphEdge> edges, boolean truncated, long pendingSources) {
}
