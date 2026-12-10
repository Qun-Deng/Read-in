package com.readingagent.modules.assistant.model;

import java.util.List;

/**
 * Everything the answer model may rely on: citable evidence, uncited reading facts,
 * reader profile preferences, working-memory conversation summary, episodic memories,
 * and the resolved cognitive response mode.
 */
public record AssistantContext(
        List<EvidenceItem> evidence,
        List<String> facts,
        String profileReference,
        String profileGuidance,
        String rollingSummary,
        List<String> episodicMemories,
        AssistantMode mode) {

    public AssistantContext(List<EvidenceItem> evidence, List<String> facts) {
        this(evidence, facts, null, null, null, List.of(), AssistantMode.FACT_QA);
    }

    public AssistantContext(
            List<EvidenceItem> evidence,
            List<String> facts,
            String profileReference,
            String profileGuidance,
            String rollingSummary,
            List<String> episodicMemories) {
        this(evidence, facts, profileReference, profileGuidance, rollingSummary, episodicMemories, AssistantMode.FACT_QA);
    }

    public AssistantContext {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        facts = facts == null ? List.of() : List.copyOf(facts);
        episodicMemories = episodicMemories == null ? List.of() : List.copyOf(episodicMemories);
        mode = mode == null || mode == AssistantMode.AUTO ? AssistantMode.FACT_QA : mode;
    }
}
