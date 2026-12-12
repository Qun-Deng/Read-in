package com.readingagent.modules.readingagent.model;

/**
 * Response returned when a reader confirms a Human-in-the-Loop agent action card.
 */
public record ConfirmAgentProposalResponseVO(
        String type,
        Long resourceId,
        String message) {
}
