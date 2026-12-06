package com.readingagent.modules.chat.model.vo;

import java.util.UUID;

public record ChatTurnVO(
        Long sessionId,
        UUID requestId,
        ChatMessageVO question,
        ChatMessageVO answer) {
}
