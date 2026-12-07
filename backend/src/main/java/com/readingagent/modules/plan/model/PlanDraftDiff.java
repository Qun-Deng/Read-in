package com.readingagent.modules.plan.model;

import java.util.List;

public record PlanDraftDiff(
        long basePlanId,
        long basePlanVersion,
        int preservedPastItemCount,
        int addedItemCount,
        int removedItemCount,
        int modifiedItemCount,
        List<PlanDraft.Item> preservedPastItems,
        List<Change> changes) {

    public PlanDraftDiff {
        preservedPastItems = List.copyOf(preservedPastItems);
        changes = List.copyOf(changes);
    }

    public record Change(
            Action action,
            PlanDraft.Item before,
            PlanDraft.Item after) {
    }

    public enum Action {
        ADDED,
        REMOVED,
        MODIFIED
    }
}
