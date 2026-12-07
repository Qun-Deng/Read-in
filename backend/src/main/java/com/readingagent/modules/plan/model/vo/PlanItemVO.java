package com.readingagent.modules.plan.model.vo;

import com.readingagent.modules.plan.model.ReadingPlanItem;
import java.time.LocalDate;

public record PlanItemVO(
        Long id,
        Long bookId,
        String bookTitle,
        LocalDate scheduledDate,
        int startSpineIndex,
        int startChunkIndex,
        int endSpineIndex,
        int endChunkIndex,
        int plannedMinutes,
        int position,
        ReadingPlanItem.Status status) {

    public static PlanItemVO from(ReadingPlanItem item) {
        return new PlanItemVO(
                item.id(),
                item.bookId(),
                item.bookTitle(),
                item.scheduledDate(),
                item.startSpineIndex(),
                item.startChunkIndex(),
                item.endSpineIndex(),
                item.endChunkIndex(),
                item.plannedMinutes(),
                item.position(),
                item.status());
    }
}
