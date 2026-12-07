package com.readingagent.modules.chat.model.vo;

import java.time.OffsetDateTime;

public record ChatSessionSummaryVO(
        Long id,
        String preview,
        long questionCount,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
