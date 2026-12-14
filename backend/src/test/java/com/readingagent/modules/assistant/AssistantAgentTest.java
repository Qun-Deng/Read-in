package com.readingagent.modules.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.graph.StepTrace;
import com.readingagent.modules.assistant.agent.AssistantPlanner;
import com.readingagent.modules.assistant.agent.AssistantSkill;
import com.readingagent.modules.assistant.agent.AssistantSkillLabels;
import com.readingagent.modules.assistant.agent.CitationFilter;
import com.readingagent.modules.assistant.model.AssistantMode;
import com.readingagent.modules.assistant.model.AssistantPlan;
import com.readingagent.modules.assistant.model.AssistantPlan.ToolName;
import com.readingagent.modules.assistant.model.AssistantPlan.ToolRequest;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.assistant.model.ToolResult;
import com.readingagent.modules.assistant.tool.ConceptGraphTool;
import com.readingagent.modules.assistant.tool.LibraryNoteSearchTool;
import com.readingagent.modules.assistant.tool.LibraryPassageSearchTool;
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
                1, null, null));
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

    @Test
    void streamsCitationsWithoutFlashingInventedMarkersAcrossSplitTokens() {
        var evidence = AssistantSkillLabels.label(List.of(new ToolResult(List.of(note(1), passage(2)), List.of())))
                .evidence();
        StringBuilder pending = new StringBuilder();
        StringBuilder emitted = new StringBuilder();
        for (String token : List.of("两本书写到了[", "N1", "]和伪造[", "N9", "]，以及[C", "1]与尾[")) {
            pending.append(token);
            emitted.append(CitationFilter.drainCompleteText(evidence, pending));
        }
        emitted.append(CitationFilter.flushPending(evidence, pending));

        assertThat(emitted.toString()).isEqualTo("两本书写到了[N1]和伪造，以及[C1]与尾[");
        assertThat(emitted.toString()).doesNotContain("[N9]");
    }

    @Test
    void resolvesCognitiveModeAutomaticallyOrByExplicitOverride() {
        AssistantPlan graphPlan = new AssistantPlan(List.of(new ToolRequest(ToolName.CONCEPT_GRAPH, null, "孤独")), false);
        AssistantPlan replan = new AssistantPlan(List.of(new ToolRequest(ToolName.READING_OVERVIEW, null, null)), true);

        assertThat(AssistantMode.resolve(AssistantMode.AUTO, graphPlan, "怎么看孤独")).isEqualTo(AssistantMode.IDEA_SYNTHESIS);
        assertThat(AssistantMode.resolve(AssistantMode.AUTO, replan, "帮我调整")).isEqualTo(AssistantMode.PLAN_COACH);
        assertThat(AssistantMode.resolve(AssistantMode.AUTO, new AssistantPlan(List.of(), false), "为什么默尔索会冷漠？"))
                .isEqualTo(AssistantMode.SOCRATIC_DIALOGUE);
        assertThat(AssistantMode.resolve(AssistantMode.SOCRATIC_DIALOGUE, graphPlan, "简单问下"))
                .isEqualTo(AssistantMode.SOCRATIC_DIALOGUE);
    }

    @Test
    void triggersBoundedReflectionLoopAndPropagatesUserContextOnVirtualThreads() {
        AssistantPlanner planner = (q, h) -> new AssistantPlan(
                List.of(new ToolRequest(ToolName.SEARCH_NOTES, "孤独", null)), false);
        LibraryNoteSearchTool noteSearch = mock(LibraryNoteSearchTool.class);
        LibraryPassageSearchTool passageSearch = mock(LibraryPassageSearchTool.class);
        ReadingOverviewTool overview = mock(ReadingOverviewTool.class);
        ConceptGraphTool conceptGraph = mock(ConceptGraphTool.class);

        when(noteSearch.readOnly()).thenReturn(true);
        when(passageSearch.readOnly()).thenReturn(true);
        when(overview.readOnly()).thenReturn(true);
        when(conceptGraph.readOnly()).thenReturn(true);

        when(noteSearch.execute(org.mockito.ArgumentMatchers.any())).thenReturn(ToolResult.empty());
        when(conceptGraph.execute(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
            assertThat(UserContext.getUserId()).isEqualTo(77L);
            return new ToolResult(List.of(note(10)), List.of("图谱补充关联"));
        });
        when(passageSearch.execute(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
            assertThat(UserContext.getUserId()).isEqualTo(77L);
            return new ToolResult(List.of(passage(20)), List.of());
        });

        AssistantSkill skill = new AssistantSkill(
                planner, noteSearch, passageSearch, overview, conceptGraph, 8, 5, 10_000);
        AssistantSkill.Gathered gathered = skill.gather(
                77L, 1L, "对比这两本书里的孤独", List.of(), ZoneId.of("Asia/Shanghai"),
                AssistantMode.IDEA_SYNTHESIS, step -> {});

        assertThat(gathered.reflectionRounds()).isEqualTo(1);
        assertThat(gathered.toolCalls()).isEqualTo(3);
        assertThat(gathered.context().evidence()).hasSize(2);
        assertThat(gathered.steps()).extracting(StepTrace::nodeName).containsExactly(
                AssistantSkill.NODE_LOAD_MEMORY_PROFILE,
                AssistantSkill.NODE_PLAN_AND_ROUTE,
                AssistantSkill.NODE_EXECUTE_TOOLS,
                AssistantSkill.NODE_REFLECT_AND_REFINE,
                AssistantSkill.NODE_EXECUTE_TOOLS,
                AssistantSkill.NODE_REFLECT_AND_REFINE,
                AssistantSkill.NODE_FINALIZE_CONTEXT);
    }

    @Test
    void degradesSingleToolFailureWithoutAbortingAssistantTurn() {
        AssistantPlanner planner = (q, h) -> new AssistantPlan(
                List.of(
                        new ToolRequest(ToolName.SEARCH_NOTES, "孤独", null),
                        new ToolRequest(ToolName.SEARCH_PASSAGES, "孤独", null)),
                false);
        LibraryNoteSearchTool noteSearch = mock(LibraryNoteSearchTool.class);
        LibraryPassageSearchTool passageSearch = mock(LibraryPassageSearchTool.class);
        ReadingOverviewTool overview = mock(ReadingOverviewTool.class);
        ConceptGraphTool conceptGraph = mock(ConceptGraphTool.class);

        when(noteSearch.readOnly()).thenReturn(true);
        when(passageSearch.readOnly()).thenReturn(true);
        when(overview.readOnly()).thenReturn(true);
        when(conceptGraph.readOnly()).thenReturn(true);

        when(noteSearch.execute(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new ToolResult(List.of(note(10)), List.of()));
        when(passageSearch.execute(org.mockito.ArgumentMatchers.any()))
                .thenThrow(new RuntimeException("HTTP 404 embeddings unsupported"));

        AssistantSkill skill = new AssistantSkill(
                planner, noteSearch, passageSearch, overview, conceptGraph, 6, 4, 10_000);
        AssistantSkill.Gathered gathered = skill.gather(
                77L, 1L, "最近读的书里孤独怎么出现？", List.of(), ZoneId.of("Asia/Shanghai"),
                AssistantMode.FACT_QA, step -> {});

        assertThat(gathered.context().evidence()).hasSize(1);
        assertThat(gathered.context().evidence().getFirst().label()).isEqualTo("N1");
    }
}
