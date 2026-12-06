package com.readingagent.modules.profile.service.impl;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.profile.evidence.ReaderProfileEvidenceSkill;
import com.readingagent.modules.profile.inference.InferredFacetDraft;
import com.readingagent.modules.profile.inference.ProfileFacetInference;
import com.readingagent.modules.profile.mapper.ProfileFacetMapper;
import com.readingagent.modules.profile.mapper.ReaderProfileMapper;
import com.readingagent.modules.profile.model.entity.ReaderProfile;
import com.readingagent.modules.profile.model.vo.ReaderProfileVO;
import com.readingagent.modules.profile.service.ReaderProfileService;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ReaderProfileInferenceService {
    private final ReaderProfileMapper profileMapper;
    private final ProfileFacetMapper facetMapper;
    private final Optional<ProfileFacetInference> inference;
    private final ReaderProfileEvidenceSkill evidenceSkill;
    private final ReaderProfileInferenceWriter writer;
    private final ReaderProfileService profileService;
    private final long refreshLockMs;

    public ReaderProfileInferenceService(
            ReaderProfileMapper profileMapper,
            ProfileFacetMapper facetMapper,
            Optional<ProfileFacetInference> inference,
            ReaderProfileEvidenceSkill evidenceSkill,
            ReaderProfileInferenceWriter writer,
            ReaderProfileService profileService,
            @Value("${profile.inference.refresh-lock-ms:120000}") long refreshLockMs) {
        this.profileMapper = profileMapper;
        this.facetMapper = facetMapper;
        this.inference = inference;
        this.evidenceSkill = evidenceSkill;
        this.writer = writer;
        this.profileService = profileService;
        this.refreshLockMs = refreshLockMs;
    }

    public ReaderProfileVO refresh(UUID requestId) {
        Long userId = currentUserId();
        profileMapper.insertIfAbsent(userId);
        ReaderProfile profile = profileMapper.find(userId);
        if (profile == null) {
            throw new IllegalStateException("Reader profile disappeared");
        }
        if (requestId.equals(profile.lastRefreshRequestId())
                && profile.refreshingSince() == null) {
            return profileService.getProfile();
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        OffsetDateTime staleBefore = now.minusNanos(refreshLockMs * 1_000_000L);
        if (profile.refreshingSince() != null && profile.refreshingSince().isAfter(staleBefore)) {
            throw new BusinessException(409, "Profile refresh is already in progress");
        }
        if (profileMapper.claimRefresh(userId, requestId, now, staleBefore) == null) {
            ReaderProfile current = profileMapper.find(userId);
            if (current != null && requestId.equals(current.lastRefreshRequestId())
                    && current.refreshingSince() == null) {
                return profileService.getProfile();
            }
            throw new BusinessException(409, "Profile refresh is already in progress");
        }

        try {
            var evidence = evidenceSkill.collect();
            var drafts = evidence.isEmpty()
                    ? List.<InferredFacetDraft>of()
                    : inference.orElseThrow(() ->
                            new BusinessException(503, "Language model is not configured"))
                            .infer(facetMapper.listExplicitAll(userId), evidence);
            writer.complete(userId, requestId, evidence, drafts);
            return profileService.getProfile();
        } catch (RuntimeException exception) {
            profileMapper.releaseRefresh(userId, requestId);
            throw exception;
        }
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }
}
