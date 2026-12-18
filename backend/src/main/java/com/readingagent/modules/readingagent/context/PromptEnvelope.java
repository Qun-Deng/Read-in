package com.readingagent.modules.readingagent.context;

import com.readingagent.modules.assistant.model.EvidenceItem;
import java.util.List;
import java.util.Map;

/**
 * Final hydrated prompt bundle produced by {@link GranularContextAssembler}:
 * {@code staticPrefixSystemPrompt} is strictly deterministic for L0 provider KV-cache reuse,
 * while {@code dynamicUserPrompt} carries the scope-specific evidence topology and current question.
 */
public record PromptEnvelope(
        String staticPrefixSystemPrompt,
        String dynamicUserPrompt,
        List<EvidenceItem> hydratedEvidence,
        int estimatedEvidenceTokens,
        String topologyLabel,
        Map<String, String> sentences) {
    public PromptEnvelope {
        hydratedEvidence = List.copyOf(hydratedEvidence);
        sentences = Map.copyOf(sentences);
    }

    public PromptEnvelope(String system, String prompt, List<EvidenceItem> evidence, int tokens, String topology) {
        this(system, prompt, evidence, tokens, topology, Map.of());
    }
}
