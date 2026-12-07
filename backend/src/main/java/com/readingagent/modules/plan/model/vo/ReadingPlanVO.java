package com.readingagent.modules.plan.model.vo;

import com.readingagent.modules.plan.model.ReadingPlan;
import com.readingagent.modules.plan.model.ReadingPlanItem;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

public record ReadingPlanVO(
        Long id,
        Long version,
        ReadingPlan.Status status,
        LocalDate startDate,
        LocalDate endDate,
        int dailyMinutes,
        Long sourceProposalId,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        List<PlanItemVO> items) {

    public ReadingPlanVO {
        items = List.copyOf(items);
    }

    public static ReadingPlanVO from(ReadingPlan plan, List<ReadingPlanItem> items) {
        return new ReadingPlanVO(
                plan.id(),
                plan.version(),
                plan.status(),
                plan.startDate(),
                plan.endDate(),
                plan.dailyMinutes(),
                plan.sourceProposalId(),
                plan.createdAt(),
                plan.updatedAt(),
                items.stream().map(PlanItemVO::from).toList());
    }
}
