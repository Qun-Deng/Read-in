package com.readingagent.modules.profile.model.dto;

import com.readingagent.modules.profile.model.ProfileFacetType;
import com.readingagent.modules.profile.model.ProfileStance;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreatePreferenceRequest(
        @NotNull ProfileFacetType type,
        @NotBlank @Size(max = 200) String value,
        @NotNull ProfileStance stance) {
}
