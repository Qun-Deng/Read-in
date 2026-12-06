package com.readingagent.modules.profile.service.impl;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.profile.evidence.mapper.ProfileEvidenceMapper;
import com.readingagent.modules.profile.mapper.ProfileFacetMapper;
import com.readingagent.modules.profile.mapper.ReaderProfileMapper;
import com.readingagent.modules.profile.model.dto.CreatePreferenceRequest;
import com.readingagent.modules.profile.model.dto.UpdatePreferenceRequest;
import com.readingagent.modules.profile.model.entity.ProfileFacet;
import com.readingagent.modules.profile.model.entity.ReaderProfile;
import com.readingagent.modules.profile.model.vo.ProfileEvidenceVO;
import com.readingagent.modules.profile.model.vo.ProfileFacetVO;
import com.readingagent.modules.profile.model.vo.ReaderProfileVO;
import com.readingagent.modules.profile.service.ReaderProfileService;
import com.readingagent.modules.profile.validation.ProfileValueNormalizer;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReaderProfileServiceImpl implements ReaderProfileService {
    private static final int MAX_EXPLICIT_PREFERENCES = 50;

    private final ReaderProfileMapper profileMapper;
    private final ProfileFacetMapper facetMapper;
    private final ProfileEvidenceMapper evidenceMapper;

    public ReaderProfileServiceImpl(
            ReaderProfileMapper profileMapper,
            ProfileFacetMapper facetMapper,
            ProfileEvidenceMapper evidenceMapper) {
        this.profileMapper = profileMapper;
        this.facetMapper = facetMapper;
        this.evidenceMapper = evidenceMapper;
    }

    @Override
    public ReaderProfileVO getProfile() {
        Long userId = currentUserId();
        ReaderProfile profile = profileMapper.find(userId);
        if (profile == null) {
            return new ReaderProfileVO(0L, List.of(), List.of(), null);
        }
        return response(userId, profile.version(), profile.updatedAt());
    }

    @Override
    @Transactional
    public ProfileFacetVO createPreference(CreatePreferenceRequest request) {
        Long userId = currentUserId();
        ReaderProfile profile = lockProfile(userId);
        String value = ProfileValueNormalizer.display(request.value());
        String normalized = ProfileValueNormalizer.identity(value);
        String type = request.type().name();
        String stance = request.stance().name();
        ProfileFacet existing = facetMapper.findExplicitIdentity(
                userId, type, normalized, stance);
        if (existing != null) {
            return ProfileFacetVO.from(existing);
        }
        if (facetMapper.countExplicit(userId) >= MAX_EXPLICIT_PREFERENCES) {
            throw new BusinessException(409, "Too many explicit profile preferences");
        }
        Long id = facetMapper.insertExplicitIdempotent(
                userId, type, value, normalized, stance);
        ProfileFacet stored = id == null
                ? facetMapper.findExplicitIdentity(userId, type, normalized, stance)
                : facetMapper.findExplicit(userId, id);
        if (stored == null) {
            throw new IllegalStateException("Profile preference disappeared after insert");
        }
        if (id != null) {
            profileMapper.incrementVersion(userId);
        } else if (profile.version() == 0) {
            throw new IllegalStateException("Conflicting profile preference disappeared");
        }
        return ProfileFacetVO.from(stored);
    }

    @Override
    @Transactional
    public ProfileFacetVO updatePreference(Long facetId, UpdatePreferenceRequest request) {
        Long userId = currentUserId();
        lockProfile(userId);
        ProfileFacet current = requireExplicit(userId, facetId);
        String value = ProfileValueNormalizer.display(request.value());
        String normalized = ProfileValueNormalizer.identity(value);
        String type = request.type().name();
        String stance = request.stance().name();
        if (current.getFacetType().equals(type)
                && current.getFacetValue().equals(value)
                && current.getStance().equals(stance)) {
            return ProfileFacetVO.from(current);
        }
        ProfileFacet conflict = facetMapper.findExplicitIdentity(userId, type, normalized, stance);
        if (conflict != null && !conflict.getId().equals(facetId)) {
            throw new BusinessException(409, "An equivalent profile preference already exists");
        }
        int updated = facetMapper.updateExplicit(
                userId, facetId, type, value, normalized, stance);
        if (updated == 0) {
            throw new BusinessException(404, "Profile preference not found");
        }
        profileMapper.incrementVersion(userId);
        return ProfileFacetVO.from(requireExplicit(userId, facetId));
    }

    @Override
    @Transactional
    public ReaderProfileVO deletePreference(Long facetId) {
        Long userId = currentUserId();
        ReaderProfile profile = lockProfile(userId);
        int deleted = facetMapper.deleteExplicit(userId, facetId);
        Long version = profile.version();
        if (deleted > 0) {
            version = profileMapper.incrementVersion(userId);
            profile = profileMapper.find(userId);
            if (profile == null) {
                throw new IllegalStateException("Reader profile disappeared after version update");
            }
        }
        return response(userId, version, profile.updatedAt());
    }

    private ReaderProfile lockProfile(Long userId) {
        profileMapper.insertIfAbsent(userId);
        ReaderProfile profile = profileMapper.lock(userId);
        if (profile == null) {
            throw new IllegalStateException("Reader profile lock disappeared");
        }
        return profile;
    }

    private ProfileFacet requireExplicit(Long userId, Long facetId) {
        if (facetId == null || facetId <= 0) {
            throw new BusinessException(404, "Profile preference not found");
        }
        ProfileFacet facet = facetMapper.findExplicit(userId, facetId);
        if (facet == null) {
            throw new BusinessException(404, "Profile preference not found");
        }
        return facet;
    }

    private ReaderProfileVO response(Long userId, Long version, java.time.OffsetDateTime updatedAt) {
        Map<Long, List<ProfileEvidenceVO>> evidence = evidenceMapper.facetEvidence(userId).stream()
                .collect(Collectors.groupingBy(
                        ProfileEvidenceMapper.FacetEvidenceRow::facetId,
                        Collectors.mapping(
                                row -> new ProfileEvidenceVO(
                                        com.readingagent.modules.profile.evidence.model.ProfileEvidenceType
                                                .valueOf(row.evidenceType()),
                                        row.sourceId(),
                                        row.bookId(),
                                        row.label()),
                                Collectors.toList())));
        return new ReaderProfileVO(
                version,
                facetMapper.listExplicit(userId).stream().map(ProfileFacetVO::from).toList(),
                facetMapper.listInferred(userId).stream()
                        .map(facet -> ProfileFacetVO.from(
                                facet, evidence.getOrDefault(facet.getId(), List.of())))
                        .toList(),
                updatedAt);
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }
}
