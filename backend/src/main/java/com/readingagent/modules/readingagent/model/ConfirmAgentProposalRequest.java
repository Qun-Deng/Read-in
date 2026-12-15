package com.readingagent.modules.readingagent.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.UUID;

/**
 * Request body for {@code POST /api/agent/proposals/confirm}.
 */
public record ConfirmAgentProposalRequest(
        @NotBlank(message = "type is required") String type,
        @NotNull(message = "payload is required") Map<String, Object> payload,
        UUID requestId,
        Integer actionIndex,
        @Size(max = 10000) String editedContent) {
    public ConfirmAgentProposalRequest(String type, Map<String, Object> payload, UUID requestId, Integer actionIndex) {
        this(type, payload, requestId, actionIndex, null);
    }
}
