package com.readingagent.modules.chat.model.vo;

import java.time.OffsetDateTime;
import java.util.List;

public record ChatConversationVO(
        Long id,
        Long bookId,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        List<ChatMessageDetailVO> messages) {

    public ChatConversationVO {
        messages = List.copyOf(messages);
    }
}
