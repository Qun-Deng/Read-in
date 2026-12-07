package com.readingagent.modules.plan.model.dto;

import com.readingagent.modules.plan.model.InitialPlanInput;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record CreatePlanProposalRequest(
        @NotNull UUID requestId,
        @NotNull LocalDate startDate,
        @Min(7) @Max(30) int days,
        @Min(10) @Max(120) int dailyMinutes,
        @Size(max = 20) List<@Positive Long> selectedBookIds) {

    public InitialPlanInput toInput() {
        return new InitialPlanInput(startDate, days, dailyMinutes, selectedBookIds);
    }
}
