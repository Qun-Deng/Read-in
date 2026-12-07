package com.readingagent.modules.assistant.model.vo;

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
        List<AssistantActionVO> actions) {
}
