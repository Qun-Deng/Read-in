package com.readingagent.modules.plan.model;

import com.readingagent.modules.plan.tool.PlanProfileTool;
import com.readingagent.modules.plan.tool.PlanReadingBehaviorTool;
import java.util.List;

public record PlanRankerInput(
        InitialPlanInput request,
        PlanProfileTool.Snapshot profile,
        PlanReadingBehaviorTool.Snapshot behavior,
        List<CandidateBook> books) {

    public PlanRankerInput {
        books = List.copyOf(books);
    }

    public record CandidateBook(
            long bookId,
            String title,
            String readingStatus,
            int progressPercent,
            Integer currentSpineIndex,
            int chapterCount,
            long estimatedCharacters) {
    }
}
