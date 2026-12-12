package com.readingagent.modules.plan.model;

import java.time.LocalDate;

public record ReadingPlanItem(
        Long id, Long planId, Long bookId, LocalDate scheduledDate,
        int startSpineIndex, int startChunkIndex, int endSpineIndex, int endChunkIndex,
        int plannedMinutes, int position, Status status, String bookTitle,
        String startChapterTitle, String endChapterTitle) {

    public ReadingPlanItem(
            Long id, Long planId, Long bookId, LocalDate scheduledDate,
            int startSpineIndex, int startChunkIndex, int endSpineIndex, int endChunkIndex,
            int plannedMinutes, int position, Status status, String bookTitle) {
        this(id, planId, bookId, scheduledDate, startSpineIndex, startChunkIndex,
                endSpineIndex, endChunkIndex, plannedMinutes, position, status, bookTitle,
                null, null);
    }

    public enum Status { PLANNED, COMPLETED, SKIPPED }

    public record Slot(
            long bookId, LocalDate scheduledDate,
            int startSpineIndex, int startChunkIndex, int endSpineIndex, int endChunkIndex,
            int plannedMinutes, int position) {}
}
