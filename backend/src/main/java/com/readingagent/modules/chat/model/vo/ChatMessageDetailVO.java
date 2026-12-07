package com.readingagent.modules.chat.model.vo;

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
        List<ChatCitationVO> citations) {

    public ChatMessageDetailVO {
        citations = List.copyOf(citations);
    }
}
