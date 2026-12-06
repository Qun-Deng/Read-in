package com.readingagent.modules.chat.model.vo;

import java.util.UUID;

public record ChatStreamMeta(Long sessionId, UUID requestId) {
}
