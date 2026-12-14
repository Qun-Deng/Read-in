package com.readingagent.modules.readingagent.model;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/**
 * Unified request payload for {@code POST /api/agent/stream}.
 */
public record ReadingAgentRequest(
        Long sessionId,
        @NotNull(message = "requestId is required") UUID requestId,
        @NotBlank(message = "question is required")
        @Size(max = 2000, message = "question must not exceed 2000 characters") String question,
        @Size(max = 64) String intentHint,
        @Valid ReadingScope scope,
        UUID replyTo,
        @Valid ReadingLink readingLink) {

    public ReadingAgentRequest(Long sessionId, UUID requestId, String question, String intentHint,
                               ReadingScope scope, UUID replyTo) {
        this(sessionId, requestId, question, intentHint, scope, replyTo, null);
    }

    public ReadingAgentRequest(Long sessionId, UUID requestId, String question, String intentHint, ReadingScope scope) {
        this(sessionId, requestId, question, intentHint, scope, null);
    }

    public ReadingScope effectiveScope() {
        return scope != null ? scope : ReadingScope.library();
    }
}
