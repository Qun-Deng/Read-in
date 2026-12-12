package com.readingagent.modules.plan.replan;

import com.readingagent.modules.plan.model.PlanDraft;
import com.readingagent.modules.plan.model.PlanIntensity;
import com.readingagent.modules.plan.model.PlanRankingResponse;
import com.readingagent.modules.plan.model.ReadingPlan;
import com.readingagent.modules.plan.model.ReadingPlanItem;
import com.readingagent.modules.plan.model.ReplanTrigger;
import com.readingagent.modules.plan.persistence.ReadingPlanStore;
import com.readingagent.modules.plan.service.DeterministicPlanAllocator;
import com.readingagent.modules.plan.service.PlanDraftValidator;
import com.readingagent.modules.plan.tool.PlanAdherenceTool;
import com.readingagent.modules.plan.tool.PlanBookOutlineTool;
import com.readingagent.modules.plan.tool.PlanProfileTool;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlanReplanAdjustedTest {

    @Test
    @SuppressWarnings("unchecked")
    void explicitTargetDailyMinutesBypassesFailingAdherenceGateAndReallocatesFutureDays() {
        ReadingPlanStore store = mock(ReadingPlanStore.class);
        PlanProfileTool profileTool = mock(PlanProfileTool.class);
        PlanAdherenceTool adherenceTool = mock(PlanAdherenceTool.class);
        PlanBookOutlineTool outlineTool = mock(PlanBookOutlineTool.class);
        PlanDraftValidator validator = mock(PlanDraftValidator.class);
        DeterministicPlanAllocator allocator = mock(DeterministicPlanAllocator.class);
        ReplanExplainer explainer = mock(ReplanExplainer.class);

        LocalDate today = LocalDate.now();
        LocalDate start = today.minusDays(1);
        LocalDate end = today.plusDays(6);
        ReadingPlan activePlan = new ReadingPlan(
                10L, 1L, ReadingPlan.Status.ACTIVE, start, end, 30, 1L, OffsetDateTime.now(), OffsetDateTime.now());
        when(store.active()).thenReturn(activePlan);
        when(store.items(10L)).thenReturn(List.of(
                new ReadingPlanItem(1L, 10L, 7L, today, 1, 0, 1, 4, 30, 1, ReadingPlanItem.Status.COMPLETED, "夜航西飞"),
                new ReadingPlanItem(2L, 10L, 7L, today.plusDays(1), 2, 5, 2, 10, 30, 1, ReadingPlanItem.Status.PLANNED, "夜航西飞")));

        // Perfect adherence (normally rejected by automatic replan gate).
        when(adherenceTool.readOnly()).thenReturn(true);
        when(profileTool.readOnly()).thenReturn(true);
        when(outlineTool.readOnly()).thenReturn(true);
        when(adherenceTool.execute(any())).thenReturn(new PlanAdherenceTool.Snapshot(
                true, 10L, 1L, start, end, start, today, 1, 1, 0, 30.0, 30.0, 1.0, 0.0, List.of(), List.of()));
        when(profileTool.execute(any())).thenReturn(new PlanProfileTool.Snapshot(1L, List.of(), 0, false));
        var chapter = new PlanBookOutlineTool.Chapter(2, "第二章", 5, 10, 4000L);
        var bookOutline = new PlanBookOutlineTool.BookOutline(
                7L, "夜航西飞", "READING", BigDecimal.valueOf(25), 2, "READY", List.of(chapter), 0);
        when(outlineTool.execute(any())).thenReturn(new PlanBookOutlineTool.Snapshot(List.of(bookOutline), false, false));
        when(validator.eligibleBooks(any(Set.class), any())).thenReturn(List.of(bookOutline));
        when(validator.normalizeRanking(any(), any())).thenReturn(
                new PlanRankingResponse(List.of(7L), PlanIntensity.BALANCED));

        PlanDraft futureDraft = new PlanDraft(
                today.plusDays(1), end, 15, 500, true, false, PlanIntensity.BALANCED, List.of(7L),
                List.of(new PlanDraft.Item(7L, "夜航西飞", today.plusDays(1), 2, 5, 2, 7, 15, 1)),
                null);
        when(allocator.allocate(any(), anyInt(), anyInt(), any(), any(), anyBoolean(), any(Map.class)))
                .thenReturn(futureDraft);

        PlanReplanGenerator generator = new PlanReplanGenerator(
                store, profileTool, adherenceTool, outlineTool, validator, allocator, explainer,
                5, 3, 30000L, 10, 20, 2, 0.75, 0.60, 20.0, 0.70, 5);

        PlanReplanGenerator.Preparation preparation = generator.prepareAdjusted(ReplanTrigger.MANUAL, 15);

        ArgumentCaptor<Integer> dailyMinutesCaptor = ArgumentCaptor.forClass(Integer.class);
        verify(allocator).allocate(any(), anyInt(), dailyMinutesCaptor.capture(), any(), any(), anyBoolean(), any(Map.class));
        assertThat(dailyMinutesCaptor.getValue()).isEqualTo(15);
        assertThat(preparation.draft().diff().modifiedItemCount()).isEqualTo(1);
        // Preserved past day had 30 minutes, so draft dailyMinutes remains >= 30 for validator consistency.
        assertThat(preparation.draft().dailyMinutes()).isEqualTo(30);
    }
}
