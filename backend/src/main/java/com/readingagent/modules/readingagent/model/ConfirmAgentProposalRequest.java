package com.readingagent.modules.readingagent.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Map;

/**
 * Request body for {@code POST /api/agent/proposals/confirm}.
 */
public record ConfirmAgentProposalRequest(
        @NotBlank(message = "type is required") String type,
        @NotNull(message = "payload is required") Map<String, Object> payload) {
}
