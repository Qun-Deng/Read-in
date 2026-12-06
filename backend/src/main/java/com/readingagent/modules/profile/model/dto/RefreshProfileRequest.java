package com.readingagent.modules.profile.model.dto;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record RefreshProfileRequest(@NotNull UUID requestId) {
}
