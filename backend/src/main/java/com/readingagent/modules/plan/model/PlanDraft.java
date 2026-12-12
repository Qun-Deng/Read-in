package com.readingagent.modules.plan.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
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

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Item(
            long bookId,
            String bookTitle,
            LocalDate scheduledDate,
            int startSpineIndex,
            int startChunkIndex,
            int endSpineIndex,
            int endChunkIndex,
            int plannedMinutes,
            int position,
            String startChapterTitle,
            String endChapterTitle) {

        @JsonCreator
        public Item(
                long bookId,
                String bookTitle,
                LocalDate scheduledDate,
                int startSpineIndex,
                int startChunkIndex,
                int endSpineIndex,
                int endChunkIndex,
                int plannedMinutes,
                int position,
                String startChapterTitle,
                String endChapterTitle) {
            this.bookId = bookId;
            this.bookTitle = bookTitle;
            this.scheduledDate = scheduledDate;
            this.startSpineIndex = startSpineIndex;
            this.startChunkIndex = startChunkIndex;
            this.endSpineIndex = endSpineIndex;
            this.endChunkIndex = endChunkIndex;
            this.plannedMinutes = plannedMinutes;
            this.position = position;
            this.startChapterTitle = startChapterTitle;
            this.endChapterTitle = endChapterTitle;
        }

        public Item(
                long bookId,
                String bookTitle,
                LocalDate scheduledDate,
                int startSpineIndex,
                int startChunkIndex,
                int endSpineIndex,
                int endChunkIndex,
                int plannedMinutes,
                int position) {
            this(bookId, bookTitle, scheduledDate, startSpineIndex, startChunkIndex,
                    endSpineIndex, endChunkIndex, plannedMinutes, position, null, null);
        }
    }
}
