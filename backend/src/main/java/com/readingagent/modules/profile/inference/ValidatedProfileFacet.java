package com.readingagent.modules.profile.inference;

import com.readingagent.modules.profile.evidence.model.ProfileEvidenceRef;
import com.readingagent.modules.profile.model.ProfileFacetType;
import com.readingagent.modules.profile.model.ProfileStance;
import java.math.BigDecimal;
import java.util.List;

public record ValidatedProfileFacet(
        ProfileFacetType type,
        String value,
        String normalizedValue,
        ProfileStance stance,
        BigDecimal confidence,
        String statement,
        List<ProfileEvidenceRef> evidence) {
}
