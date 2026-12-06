package com.readingagent.modules.profile.validation;

import com.readingagent.modules.profile.evidence.model.ProfileEvidenceBundle;
import com.readingagent.modules.profile.evidence.model.ProfileEvidenceRef;
import com.readingagent.modules.profile.inference.InferredFacetDraft;
import com.readingagent.modules.profile.inference.ValidatedProfileFacet;
import com.readingagent.modules.profile.model.ProfileFacetType;
import com.readingagent.modules.profile.model.entity.ProfileFacet;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class ProfileInferenceValidator {
    static final int MAX_FACETS = 6;
    static final int MAX_EVIDENCE_PER_FACET = 5;
    static final BigDecimal MIN_CONFIDENCE = new BigDecimal("0.40");
    private static final Set<ProfileFacetType> ALLOWED_TYPES = Set.of(
            ProfileFacetType.TOPIC,
            ProfileFacetType.READING_WINDOW,
            ProfileFacetType.SESSION_LENGTH,
            ProfileFacetType.ENGAGEMENT,
            ProfileFacetType.REFLECTION_STYLE);

    public List<ValidatedProfileFacet> validate(
            List<ProfileFacet> explicitPreferences,
            ProfileEvidenceBundle bundle,
            List<InferredFacetDraft> drafts) {
        if (drafts == null || drafts.isEmpty()) {
            return List.of();
        }
        Map<String, ProfileEvidenceRef> allowedEvidence = new LinkedHashMap<>();
        bundle.references().forEach(reference -> allowedEvidence.put(reference.key(), reference));
        Set<String> explicitIdentities = explicitPreferences.stream()
                .map(facet -> identity(facet.getFacetType(), facet.getFacetValue()))
                .collect(java.util.stream.Collectors.toSet());
        Set<String> accepted = new LinkedHashSet<>();
        return drafts.stream()
                .filter(draft -> valid(draft, allowedEvidence, explicitIdentities, accepted))
                .limit(MAX_FACETS)
                .map(draft -> validateCandidate(draft, allowedEvidence))
                .toList();
    }

    private boolean valid(
            InferredFacetDraft draft,
            Map<String, ProfileEvidenceRef> allowedEvidence,
            Set<String> explicitIdentities,
            Set<String> accepted) {
        if (draft == null || draft.type() == null || draft.stance() == null
                || !ALLOWED_TYPES.contains(draft.type())
                || draft.value() == null || draft.value().isBlank()
                || draft.value().trim().length() > 200
                || draft.statement() == null || draft.statement().isBlank()
                || draft.statement().trim().length() > 500
                || draft.confidence() == null
                || draft.confidence().compareTo(MIN_CONFIDENCE) < 0
                || draft.confidence().compareTo(BigDecimal.ONE) > 0
                || draft.evidenceKeys() == null || draft.evidenceKeys().isEmpty()
                || draft.evidenceKeys().size() > MAX_EVIDENCE_PER_FACET
                || draft.evidenceKeys().stream().anyMatch(key -> !allowedEvidence.containsKey(key))) {
            return false;
        }
        String normalized = ProfileValueNormalizer.identity(draft.value());
        if (normalized.isBlank()) {
            return false;
        }
        String identity = draft.type().name() + "|" + normalized;
        return !explicitIdentities.contains(identity) && accepted.add(identity);
    }

    private ValidatedProfileFacet validateCandidate(
            InferredFacetDraft draft, Map<String, ProfileEvidenceRef> allowedEvidence) {
        String value = ProfileValueNormalizer.display(draft.value());
        String statement = draft.statement().trim().replaceAll("\\s+", " ");
        List<ProfileEvidenceRef> evidence = draft.evidenceKeys().stream()
                .distinct()
                .map(allowedEvidence::get)
                .toList();
        return new ValidatedProfileFacet(
                draft.type(),
                value,
                ProfileValueNormalizer.identity(value),
                draft.stance(),
                draft.confidence(),
                statement,
                evidence);
    }

    private String identity(String type, String value) {
        return type + "|" + ProfileValueNormalizer.identity(value);
    }
}
