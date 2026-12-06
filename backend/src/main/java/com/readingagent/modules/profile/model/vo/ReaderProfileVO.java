package com.readingagent.modules.profile.model.vo;

import java.time.OffsetDateTime;
import java.util.List;

public record ReaderProfileVO(
        Long version,
        List<ProfileFacetVO> explicitPreferences,
        List<ProfileFacetVO> inferredFacets,
        OffsetDateTime updatedAt) {
}
