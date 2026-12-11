package com.readingagent.modules.readingagent.context;

import com.readingagent.modules.assistant.model.EvidenceItem;
import java.util.List;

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
        String topologyLabel) {
}
