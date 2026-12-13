package com.readingagent.modules.readingagent.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.readingagent.modules.assistant.model.vo.AssistantCitationVO;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Final SSE {@code done} payload emitted by {@code POST /api/agent/stream}.
 */
public record ReadingAgentResponseVO(
        Long sessionId,
        UUID requestId,
        String scopeLevel,
        boolean spoilerGuard,
        String content,
        List<AssistantCitationVO> citations,
        List<AgentActionProposal> actions,
        @JsonInclude(JsonInclude.Include.NON_NULL) TurnUsage usage,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> choices) {

    public ReadingAgentResponseVO(
            Long sessionId,
            UUID requestId,
            String scopeLevel,
            boolean spoilerGuard,
            String content,
            List<AssistantCitationVO> citations,
            List<AgentActionProposal> actions) {
        this(sessionId, requestId, scopeLevel, spoilerGuard, content, citations, actions, null, List.of());
    }

    public record TurnUsage(
            Long runId,
            String model,
            Integer promptTokens,
            Integer completionTokens,
            Integer totalTokens,
            BigDecimal costUsd,
            long durationMs,
            boolean fallbackUsed) {
    }
}
