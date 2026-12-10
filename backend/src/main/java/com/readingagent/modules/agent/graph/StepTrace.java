package com.readingagent.modules.agent.graph;

/** One completed node execution inside a StateGraph run. */
public record StepTrace(int stepIndex, String nodeName, String summary, long durationMs) {
}
