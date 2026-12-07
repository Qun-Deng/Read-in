package com.readingagent.modules.plan.service;

import com.readingagent.modules.agent.budget.AgentBudgetExceededException;
import com.readingagent.modules.plan.model.InitialPlanInput;
import com.readingagent.modules.plan.ranking.PlanRanker;
import com.readingagent.modules.plan.tool.PlanBookOutlineTool;
import com.readingagent.modules.plan.tool.PlanProfileTool;
import com.readingagent.modules.plan.tool.PlanReadingBehaviorTool;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlanProposalGeneratorBudgetTest {
    @Test
    void stopsBeforeTheOutlineToolWhenTheToolCallBudgetIsExhausted() {
        PlanProfileTool profile = mock(PlanProfileTool.class);
        PlanReadingBehaviorTool behavior = mock(PlanReadingBehaviorTool.class);
        PlanBookOutlineTool outline = mock(PlanBookOutlineTool.class);
        when(profile.readOnly()).thenReturn(true);
        when(behavior.readOnly()).thenReturn(true);
        when(outline.readOnly()).thenReturn(true);
        when(profile.execute(any())).thenReturn(
                new PlanProfileTool.Snapshot(0, List.of(), 0, false));
        when(behavior.execute(any())).thenReturn(new PlanReadingBehaviorTool.Snapshot(
                LocalDate.now().minusDays(27), LocalDate.now(), 28,
                0, 0, 0, 0, 0, null,
                PlanReadingBehaviorTool.Window.UNKNOWN));
        PlanProposalGenerator generator = new PlanProposalGenerator(
                profile,
                behavior,
                outline,
                mock(PlanRanker.class),
                mock(PlanDraftValidator.class),
                mock(DeterministicPlanAllocator.class),
                5,
                2,
                10_000,
                10,
                20);

        assertThatThrownBy(() -> generator.generate(new InitialPlanInput(
                LocalDate.now(), 7, 20, List.of())))
                .isInstanceOf(AgentBudgetExceededException.class)
                .hasMessage("Tool-call budget exceeded");

        verify(profile).execute(any());
        verify(behavior).execute(any());
        verify(outline).readOnly();
        verify(outline, never()).execute(any());
    }
}
