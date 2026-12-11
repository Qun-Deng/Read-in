package com.readingagent.modules.assistant.model.vo;

import java.time.OffsetDateTime;

public record AssistantSessionVO(Long id, String title, String preview, int questionCount, OffsetDateTime createdAt,
                                 OffsetDateTime updatedAt) {
}
