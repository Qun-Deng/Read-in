package com.readingagent.modules.plan.model;

import com.readingagent.modules.plan.tool.PlanAdherenceTool;
import com.readingagent.modules.plan.tool.PlanProfileTool;
import java.util.List;

public record ReplanExplainerInput(
        ReplanInput request,
        PlanProfileTool.Snapshot profile,
        PlanAdherenceTool.Snapshot adherence,
        PlanDraftDiff diff,
        List<ReplanInput.BookAdjustment> adjustments) {

    public ReplanExplainerInput {
        adjustments = List.copyOf(adjustments);
    }
}
