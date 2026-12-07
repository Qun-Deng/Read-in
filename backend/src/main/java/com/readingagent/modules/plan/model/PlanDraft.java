package com.readingagent.modules.plan.model;

import java.time.LocalDate;
import java.util.List;

public record PlanDraft(
        LocalDate startDate,
        LocalDate endDate,
        int dailyMinutes,
        int estimatedCharsPerMinute,
        boolean estimated,
        boolean overCapacity,
        PlanIntensity intensity,
        List<Long> rankedBookIds,
        List<Item> items,
        PlanDraftDiff diff) {

    public PlanDraft {
        rankedBookIds = List.copyOf(rankedBookIds);
        items = List.copyOf(items);
    }

    public record Item(
            long bookId,
            String bookTitle,
            LocalDate scheduledDate,
            int startSpineIndex,
            int startChunkIndex,
            int endSpineIndex,
            int endChunkIndex,
            int plannedMinutes,
            int position) {
    }
}
