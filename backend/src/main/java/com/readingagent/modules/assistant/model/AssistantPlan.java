package com.readingagent.modules.assistant.model;

import java.util.List;

/**
 * What the planner wants looked up before answering. proposeReplan asks for a reading-plan
 * change proposal, which the reader must confirm; the assistant never changes the plan itself.
 */
public record AssistantPlan(List<ToolRequest> tools, boolean proposeReplan) {

    public enum ToolName {
        SEARCH_NOTES,
        SEARCH_PASSAGES,
        READING_OVERVIEW,
        CONCEPT_GRAPH
    }

    /** query: search text; concept: optional concept name for CONCEPT_GRAPH. */
    public record ToolRequest(ToolName name, String query, String concept) {
    }
}
