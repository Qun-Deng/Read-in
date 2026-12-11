package com.readingagent.modules.readingagent.model;

import com.readingagent.modules.assistant.model.vo.AssistantCitationVO;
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
        List<AgentActionProposal> actions) {
}
