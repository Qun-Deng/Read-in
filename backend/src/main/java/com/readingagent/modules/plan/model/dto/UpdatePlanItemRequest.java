package com.readingagent.modules.plan.model.dto;

import com.readingagent.modules.plan.model.ReadingPlanItem;
import jakarta.validation.constraints.NotNull;

public record UpdatePlanItemRequest(@NotNull ReadingPlanItem.Status status) {
}
