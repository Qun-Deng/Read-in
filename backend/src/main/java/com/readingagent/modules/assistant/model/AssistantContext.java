package com.readingagent.modules.assistant.model;

import java.util.List;

/**
 * Everything the answer model may rely on: citable evidence, uncited reading facts,
 * reader profile preferences, working-memory conversation summary, and episodic memories.
 */
public record AssistantContext(
        List<EvidenceItem> evidence,
        List<String> facts,
        String profileReference,
        String profileGuidance,
        String rollingSummary,
        List<String> episodicMemories) {

    public AssistantContext(List<EvidenceItem> evidence, List<String> facts) {
        this(evidence, facts, null, null, null, List.of());
    }

    public AssistantContext {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        facts = facts == null ? List.of() : List.copyOf(facts);
        episodicMemories = episodicMemories == null ? List.of() : List.copyOf(episodicMemories);
    }
}
