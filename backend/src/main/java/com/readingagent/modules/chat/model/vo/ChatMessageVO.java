package com.readingagent.modules.chat.model.vo;

import com.readingagent.modules.chat.model.entity.ChatMessage;
import java.time.OffsetDateTime;

public record ChatMessageVO(
        Long id,
        String role,
        String content,
        String status,
        OffsetDateTime createdAt) {

    public static ChatMessageVO from(ChatMessage message) {
        return new ChatMessageVO(message.getId(), message.getRole(), message.getContent(),
                message.getStatus(), message.getCreatedAt());
    }
}
