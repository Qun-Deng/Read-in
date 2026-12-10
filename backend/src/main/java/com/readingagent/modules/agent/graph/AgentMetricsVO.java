package com.readingagent.modules.agent.graph;

import java.util.List;

/** Aggregated observability snapshot for a reader's StateGraph agent executions. */
public record AgentMetricsVO(
        int windowDays,
        long totalRuns,
        long completedRuns,
        long failedRuns,
        double successRate,
        double avgDurationMs,
        double p95DurationMs,
        double avgToolCalls,
        double reflectionTriggerRate,
        List<NodeMetricVO> nodeMetrics) {

    public AgentMetricsVO {
        nodeMetrics = nodeMetrics == null ? List.of() : List.copyOf(nodeMetrics);
    }

    public record NodeMetricVO(
            String nodeName,
            long invocations,
            double avgDurationMs,
            double p95DurationMs) {
    }
}
