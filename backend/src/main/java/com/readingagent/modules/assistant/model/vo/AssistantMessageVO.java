package com.readingagent.modules.assistant.model.vo;

import com.readingagent.modules.agent.graph.AgentRunVO.AgentRunStepVO;
import com.readingagent.modules.readingagent.model.ReadingAgentResponseVO.TurnUsage;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record AssistantMessageVO(
        Long id,
        UUID requestId,
        String role,
        String content,
        String status,
        OffsetDateTime createdAt,
        List<AssistantCitationVO> citations,
        List<AssistantActionVO> actions,
        List<AgentRunStepVO> steps,
        TurnUsage usage,
        List<String> choices) {

    public AssistantMessageVO {
        steps = steps == null ? List.of() : List.copyOf(steps);
    }
}
