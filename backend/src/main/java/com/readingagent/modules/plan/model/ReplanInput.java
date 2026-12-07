package com.readingagent.modules.plan.model;

import java.time.LocalDate;
import java.util.List;

public record ReplanInput(
        long basePlanId,
        long basePlanVersion,
        LocalDate evaluationDate,
        LocalDate rescheduleFromDate,
        ReplanTrigger trigger,
        int preservedItemCount,
        double adherenceRatio,
        int missedPlanDays,
        List<BookAdjustment> adjustments,
        String dedupKey) implements PlanProposalInput {

    public ReplanInput {
        adjustments = List.copyOf(adjustments);
    }

    public record BookAdjustment(
            long bookId,
            String bookTitle,
            double plannedMinutes,
            double actualMinutes,
            Double adherenceRatio,
            int futureDailyMinuteCap) {
    }
}
