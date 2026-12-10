package com.readingagent.modules.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.readingagent.modules.assistant.agent.AssistantSkillLabels;
import com.readingagent.modules.assistant.agent.CitationFilter;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.assistant.model.ToolResult;
import com.readingagent.modules.assistant.tool.ReadingOverviewTool;
import com.readingagent.modules.assistant.tool.TextSimilarity;
import com.readingagent.modules.home.HomeService;
import com.readingagent.modules.home.HomeVO;
import com.readingagent.modules.plan.model.ReadingPlan;
import com.readingagent.modules.plan.model.ReadingPlanItem;
import com.readingagent.modules.plan.model.vo.PlanItemVO;
import com.readingagent.modules.plan.model.vo.ReadingPlanVO;
import com.readingagent.modules.plan.service.PlanProposalService;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;

class AssistantAgentTest {
    private static EvidenceItem note(long id) {
        return new EvidenceItem(null, EvidenceType.NOTE, id, null, null, 1L, "B", null, "text " + id, null, null);
    }

    private static EvidenceItem passage(long id) {
        return new EvidenceItem(null, EvidenceType.PASSAGE, null, null, id, 1L, "B", null, "p " + id, null, 3);
    }

    @Test
    void labelsEachKindSeparatelyAndDropsDuplicates() {
        var context = AssistantSkillLabels.label(List.of(
                new ToolResult(List.of(note(5), passage(9)), List.of("fact a")),
                new ToolResult(List.of(note(5), note(6)), List.of("fact b"))));
        assertThat(context.evidence()).extracting(EvidenceItem::label).containsExactly("N1", "C1", "N2");
        assertThat(context.evidence()).extracting(EvidenceItem::noteId).containsExactly(5L, null, 6L);
        assertThat(context.facts()).containsExactly("fact a", "fact b");
    }

    @Test
    void keepsOnlyCitationsThatPointAtEvidence() {
        var evidence = AssistantSkillLabels.label(List.of(new ToolResult(List.of(note(1), passage(2)), List.of())))
                .evidence();
        var result = CitationFilter.apply("甲[N1]乙[C1][N1]丙[R4]丁[X1]", evidence);
        assertThat(result.text()).isEqualTo("甲[N1]乙[C1][N1]丙丁[X1]");
        assertThat(result.cited()).extracting(EvidenceItem::label).containsExactly("N1", "C1");
    }

    @Test
    void ranksTextByContainment() {
        assertThat(TextSimilarity.score("孤独", "独自飞行是一种孤独的体验")).isEqualTo(1.0);
        assertThat(TextSimilarity.score("孤独的旅人", "城市的记忆")).isLessThan(0.3);
        assertThat(TextSimilarity.score("", "anything")).isZero();
    }

    @Test
    void overviewToolCountsCompletedPlanItemsAccurately() {
        HomeService homeService = mock(HomeService.class);
        PlanProposalService planService = mock(PlanProposalService.class);
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        LocalDate today = LocalDate.now(zone);
        when(homeService.home(zone)).thenReturn(new HomeVO(
                List.of(),
                new HomeVO.Rhythm(1200, 3600, 3, 2),
                new HomeVO.Counts(2, 5, 1, 4, 2),
                List.of(),
                null,
                List.of(),
                1));
        when(planService.active()).thenReturn(new ReadingPlanVO(
                10L, 1L, ReadingPlan.Status.ACTIVE,
                today.minusDays(2), today.plusDays(4), 30, 1L,
                OffsetDateTime.now(), OffsetDateTime.now(),
                List.of(
                        new PlanItemVO(1L, 1L, "局外人", today.minusDays(2), 1, 0, 1, 2, 30, 1,
                                ReadingPlanItem.Status.COMPLETED),
                        new PlanItemVO(2L, 1L, "局外人", today.minusDays(1), 1, 3, 1, 5, 30, 1,
                                ReadingPlanItem.Status.COMPLETED),
                        new PlanItemVO(3L, 1L, "局外人", today, 2, 6, 2, 8, 30, 1,
                                ReadingPlanItem.Status.PLANNED),
                        new PlanItemVO(4L, 1L, "局外人", today.plusDays(1), 2, 9, 2, 11, 30, 1,
                                ReadingPlanItem.Status.SKIPPED))));

        ReadingOverviewTool tool = new ReadingOverviewTool(homeService, planService);
        ToolResult result = tool.execute(zone);

        assertThat(result.facts()).anyMatch(fact -> fact.contains("已完成 2/4 项"));
    }
}
