package com.readingagent.modules.profile.service.impl;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.profile.evidence.mapper.ProfileEvidenceMapper;
import com.readingagent.modules.profile.evidence.model.ProfileEvidenceBundle;
import com.readingagent.modules.profile.evidence.model.ProfileEvidenceRef;
import com.readingagent.modules.profile.inference.InferredFacetDraft;
import com.readingagent.modules.profile.inference.ValidatedProfileFacet;
import com.readingagent.modules.profile.mapper.ProfileFacetMapper;
import com.readingagent.modules.profile.mapper.ReaderProfileMapper;
import com.readingagent.modules.profile.validation.ProfileInferenceValidator;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReaderProfileInferenceWriter {
    private final ReaderProfileMapper profileMapper;
    private final ProfileFacetMapper facetMapper;
    private final ProfileEvidenceMapper evidenceMapper;
    private final ProfileInferenceValidator validator;

    public ReaderProfileInferenceWriter(
            ReaderProfileMapper profileMapper,
            ProfileFacetMapper facetMapper,
            ProfileEvidenceMapper evidenceMapper,
            ProfileInferenceValidator validator) {
        this.profileMapper = profileMapper;
        this.facetMapper = facetMapper;
        this.evidenceMapper = evidenceMapper;
        this.validator = validator;
    }

    @Transactional
    public void complete(
            Long userId,
            UUID requestId,
            ProfileEvidenceBundle bundle,
            List<InferredFacetDraft> drafts) {
        profileMapper.lock(userId);
        List<ValidatedProfileFacet> validated = validator.validate(
                facetMapper.listExplicitAll(userId), bundle, drafts);
        facetMapper.retireInferred(userId);
        for (ValidatedProfileFacet facet : validated) {
            Long facetId = facetMapper.upsertInferred(
                    userId,
                    facet.type().name(),
                    facet.value(),
                    facet.normalizedValue(),
                    facet.stance().name(),
                    facet.confidence(),
                    facet.statement());
            if (facetId == null) {
                throw new IllegalStateException("Inferred profile facet was not persisted");
            }
            evidenceMapper.deleteFacetEvidence(userId, facetId);
            for (ProfileEvidenceRef evidence : facet.evidence()) {
                evidenceMapper.insertFacetEvidence(
                        userId,
                        facetId,
                        evidence.type().name(),
                        evidence.sourceId(),
                        evidence.bookId(),
                        truncate(evidence.label(), 255));
            }
        }
        if (profileMapper.completeRefresh(userId, requestId) == null) {
            throw new BusinessException(409, "Profile refresh was superseded");
        }
    }

    private String truncate(String value, int max) {
        if (value == null || value.isBlank()) {
            return "Profile evidence";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
