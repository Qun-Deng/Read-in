package com.readingagent.modules.agent.graph;

/**
 * One executable node in an {@link AgentStateGraph}. Mutates/enriches the shared run state and
 * returns a concise human-readable summary of what the node produced for step tracing.
 */
@FunctionalInterface
public interface GraphNode<S> {
    String execute(S state);
}
