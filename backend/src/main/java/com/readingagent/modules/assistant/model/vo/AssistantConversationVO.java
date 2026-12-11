package com.readingagent.modules.assistant.model.vo;

import java.time.OffsetDateTime;
import java.util.List;

public record AssistantConversationVO(Long id, String title, OffsetDateTime createdAt, OffsetDateTime updatedAt,
                                      List<AssistantMessageVO> messages) {
}
