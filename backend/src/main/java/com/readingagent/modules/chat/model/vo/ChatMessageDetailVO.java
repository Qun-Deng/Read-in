package com.readingagent.modules.chat.model.vo;

import com.readingagent.modules.agent.graph.AgentRunVO.AgentRunStepVO;
import com.readingagent.modules.readingagent.model.ReadingAgentResponseVO.TurnUsage;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record ChatMessageDetailVO(
        Long id,
        UUID requestId,
        String role,
        String content,
        String status,
        Integer reviewSpineIndex,
        Integer maxChunkIndex,
        OffsetDateTime createdAt,
        List<ChatCitationVO> citations,
        List<AgentRunStepVO> steps,
        TurnUsage usage) {

    public ChatMessageDetailVO {
        citations = List.copyOf(citations);
        steps = steps == null ? List.of() : List.copyOf(steps);
    }
}
