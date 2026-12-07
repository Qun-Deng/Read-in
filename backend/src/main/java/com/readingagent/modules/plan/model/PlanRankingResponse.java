package com.readingagent.modules.plan.model;

import java.util.List;

public record PlanRankingResponse(
        List<Long> bookIds,
        PlanIntensity intensity) {

    public PlanRankingResponse {
        bookIds = bookIds == null ? List.of() : List.copyOf(bookIds);
        intensity = intensity == null ? PlanIntensity.BALANCED : intensity;
    }
}
