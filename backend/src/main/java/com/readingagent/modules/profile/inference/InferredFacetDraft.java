package com.readingagent.modules.profile.inference;

import com.readingagent.modules.profile.model.ProfileFacetType;
import com.readingagent.modules.profile.model.ProfileStance;
import java.math.BigDecimal;
import java.util.List;

public record InferredFacetDraft(
        ProfileFacetType type,
        String value,
        ProfileStance stance,
        BigDecimal confidence,
        String statement,
        List<String> evidenceKeys) {
}
