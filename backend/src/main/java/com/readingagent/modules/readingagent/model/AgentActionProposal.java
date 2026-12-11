package com.readingagent.modules.readingagent.model;

import java.util.Map;

/**
 * Human-in-the-Loop proposal card emitted alongside an agent answer.
 * The agent never mutates user notes, reflections, graph links or reading plans without confirmation.
 */
public record AgentActionProposal(
        String type,
        Long proposalId,
        String summary,
        Map<String, Object> payload) {

    public static final String PLAN_PROPOSAL = "PLAN_PROPOSAL";
    public static final String SAVE_ANNOTATION = "SAVE_ANNOTATION";
    public static final String DRAFT_REFLECTION = "DRAFT_REFLECTION";
    public static final String GRAPH_LINK = "GRAPH_LINK";

    public static AgentActionProposal of(String type, Long proposalId, String summary, Map<String, Object> payload) {
        return new AgentActionProposal(type, proposalId, summary, payload == null ? Map.of() : Map.copyOf(payload));
    }
}
