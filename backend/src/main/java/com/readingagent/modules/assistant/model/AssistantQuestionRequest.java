package com.readingagent.modules.assistant.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/** sessionId continues a conversation; requestId makes a retried question idempotent. */
public record AssistantQuestionRequest(
        Long sessionId,
        @NotNull UUID requestId,
        @NotBlank @Size(max = 2000) String question) {
}
