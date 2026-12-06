package com.readingagent.modules.profile.model.vo;

import com.readingagent.modules.profile.model.ProfileFacetStatus;
import com.readingagent.modules.profile.model.ProfileFacetType;
import com.readingagent.modules.profile.model.ProfileStance;
import com.readingagent.modules.profile.model.entity.ProfileFacet;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

public record ProfileFacetVO(
        Long id,
        ProfileFacetType type,
        String value,
        ProfileStance stance,
        String origin,
        BigDecimal confidence,
        String statement,
        ProfileFacetStatus status,
        List<ProfileEvidenceVO> evidence,
        OffsetDateTime lastObservedAt,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    public static ProfileFacetVO from(ProfileFacet facet) {
        return new ProfileFacetVO(
                facet.getId(),
                ProfileFacetType.valueOf(facet.getFacetType()),
                facet.getFacetValue(),
                ProfileStance.valueOf(facet.getStance()),
                facet.getOrigin(),
                facet.getConfidence(),
                facet.getStatement(),
                ProfileFacetStatus.valueOf(facet.getStatus()),
                List.of(),
                facet.getLastObservedAt(),
                facet.getCreatedAt(),
                facet.getUpdatedAt());
    }

    public static ProfileFacetVO from(ProfileFacet facet, List<ProfileEvidenceVO> evidence) {
        return new ProfileFacetVO(
                facet.getId(),
                ProfileFacetType.valueOf(facet.getFacetType()),
                facet.getFacetValue(),
                ProfileStance.valueOf(facet.getStance()),
                facet.getOrigin(),
                facet.getConfidence(),
                facet.getStatement(),
                ProfileFacetStatus.valueOf(facet.getStatus()),
                List.copyOf(evidence),
                facet.getLastObservedAt(),
                facet.getCreatedAt(),
                facet.getUpdatedAt());
    }
}
