package com.readingagent.modules.plan.model.dto;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record CreateReplanProposalRequest(@NotNull UUID requestId) {
}
