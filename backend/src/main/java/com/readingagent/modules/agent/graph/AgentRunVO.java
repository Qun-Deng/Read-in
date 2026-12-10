package com.readingagent.modules.agent.graph;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** Read-only trace projection of one StateGraph agent execution and its ordered node steps. */
public record AgentRunVO(
        Long id,
        Long sessionId,
        UUID requestId,
        String agentName,
        String mode,
        String status,
        int toolCalls,
        int reflectionRounds,
        int evidenceCount,
        int durationMs,
        String errorMessage,
        OffsetDateTime createdAt,
        OffsetDateTime finishedAt,
        List<AgentRunStepVO> steps) {

    public AgentRunVO {
        steps = steps == null ? List.of() : List.copyOf(steps);
    }

    public record AgentRunStepVO(
            int stepIndex,
            String nodeName,
            String summary,
            int durationMs,
            OffsetDateTime createdAt) {
    }
}
