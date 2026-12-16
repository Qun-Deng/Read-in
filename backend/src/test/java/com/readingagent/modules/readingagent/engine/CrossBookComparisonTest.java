package com.readingagent.modules.readingagent.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.model.RetrievedChunk;
import com.readingagent.modules.rag.service.RagRetrievalService;
import com.readingagent.modules.readingagent.engine.CrossBookComparison.Book;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import com.readingagent.modules.readingagent.task.ComparisonRequest;
import com.readingagent.modules.readingagent.task.TaskRouter;
import com.readingagent.modules.readingagent.task.TaskRouter.Task;
import com.readingagent.modules.readingagent.tool.ReaderKnowledgeTools;
import com.readingagent.modules.readingagent.tool.ScopeAwareToolBinder;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class CrossBookComparisonTest {
    private static final String QUESTION = "比较《甲》和《乙》中的离别。";
    private static final String BOTH = """
            {"support":[{"need":"A_TEXT","id":"A_TEXT_1","quote":"站台挥手"},
                        {"need":"B_TEXT","id":"B_TEXT_1","quote":"码头送行"}],"retry":[]}
            """;
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final RagRetrievalService rag = mock(RagRetrievalService.class);
    private final ReaderKnowledgeTools notes = mock(ReaderKnowledgeTools.class);
    private final ScopeAwareToolBinder binder = mock(ScopeAwareToolBinder.class);
    private final ChatModel model = mock(ChatModel.class);
    private final CrossBookComparison comparison = new CrossBookComparison(
            jdbc, rag, notes, binder, new ComparisonJudge(new ObjectMapper()));

    @BeforeEach
    void setUp() {
        books("甲", new Book(10, "甲", "作者甲"));
        books("乙", new Book(20, "乙", "作者乙"));
        when(binder.bindMap(ScopeLevel.LIBRARY)).thenReturn(Map.of(
                "search_passages", mock(ToolCallback.class), ReaderKnowledgeTools.SEARCH_NOTES, mock(ToolCallback.class)));
    }

    private void books(String title, Book... matches) {
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Book>>any(),
                eq(7L), eq(title), isNull(), isNull())).thenReturn(List.of(matches));
    }

    private RunState run(int limit, boolean locked) {
        var scope = new ResolvedScope(7, locked ? ScopeLevel.WHOLE_BOOK : ScopeLevel.LIBRARY,
                locked ? 10L : null, null, null, false, null, null, null, ZoneOffset.UTC, UUID.randomUUID());
        var budget = new RunBudget(Task.CROSS_BOOK_COMPARE, 3, limit, () -> false,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(30));
        return new RunState(scope, Task.CROSS_BOOK_COMPARE, budget, null);
    }

    private RetrievedChunk passage(long book) {
        return new RetrievedChunk(book + 1, book, book == 10 ? "站台挥手。" : "码头送行。",
                new SourceAnchor("正文", 1, 0, ""), "BODY");
    }

    private ChatResponse reply(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    @Test
    void rejectsUnalignedEventsEvenWhenBothPassagesExist() {
        var run = run(6,false);
        when(rag.retrieve(eq(10L), anyString(), eq(4), isNull())).thenReturn(List.of(passage(10)));
        when(rag.retrieve(eq(20L), anyString(), eq(4), isNull())).thenReturn(List.of(passage(20)));
        when(model.call(any(Prompt.class))).thenReturn(reply("""
                {"support":[{"need":"A_TEXT","id":"A_TEXT_1","quote":"站台挥手","event":"挥手","alignment":"DIRECT"},
                            {"need":"B_TEXT","id":"B_TEXT_1","quote":"码头送行","event":"送行","alignment":"RELATED"}],"retry":[]}
                """));
        var plan = comparison.gather(run, "比较《甲》的站台挥手与《乙》的车站迎接。", model);
        assertThat(comparison.answer(plan,run.registry.allEvidence()).synthesize()).isFalse();
        assertThat(run.registry.allEvidence()).extracting(EvidenceItem::bookId).containsExactly(10L);
    }

    @Test
    void splitsPerBookQuestionsWithoutForcingSeparateTopicsForASharedConcept() {
        String quoted = "对照《甲》和《乙》，“和气生财”和主动让步分别说什么？";
        assertThat(ComparisonRequest.parse(quoted).orElseThrow().searchTopics(quoted))
                .containsExactly("和气生财", "主动让步");
        String explicit = "比较《甲》里的城市交通与《乙》中的城乡迁徙。";
        assertThat(ComparisonRequest.parse(explicit).orElseThrow().searchTopics(explicit))
                .containsExactly("城市交通", "城乡迁徙");
        String paired = "《甲》和《乙》里，故乡和异乡分别怎么写？";
        assertThat(ComparisonRequest.parse(paired).orElseThrow().searchTopics(paired))
                .containsExactly("故乡", "异乡");
        assertThat(ComparisonRequest.parse(QUESTION).orElseThrow().searchTopics(QUESTION))
                .containsExactly("离别", "离别");
    }

    @Test
    void routesOnlyExplicitTwoTitleComparisonsAndDoesNotInferPermissionToReadNotes() {
        var router = new TaskRouter(false, false, true);
        var request = new ReadingAgentRequest(null, UUID.randomUUID(), QUESTION, null, null);
        assertThat(router.route(run(6, false).scope, request, false).task()).isEqualTo(Task.CROSS_BOOK_COMPARE);
        assertThat(new TaskRouter(true, true, false).route(run(6, false).scope, request, false).task()).isEqualTo(Task.LEGACY);
        assertThat(ComparisonRequest.parse("对照《甲》和《乙》如何写笔记。").orElseThrow().notes()).isFalse();
        assertThat(ComparisonRequest.parse("比较《甲》和《乙》，不要结合我的笔记。").orElseThrow().notes()).isFalse();
        for (String q : List.of("我读过《甲》和《乙》吗？", "比较《甲》《乙》《丙》", "联网对比《甲》和《乙》", "比较这些书")) {
            assertThat(ComparisonRequest.parse(q)).isEmpty();
        }
    }

    @Test
    void refusesScopeUpgradeAndAmbiguousOrMissingTitlesBeforeLookup() {
        var locked = comparison.gather(run(6, true), QUESTION, model);
        assertThat(locked.clarification()).contains("切换到全书架");
        verifyNoInteractions(jdbc);
        books("乙", new Book(20, "乙", "张三"), new Book(21, "乙", "李四"));
        assertThat(comparison.gather(run(6, false), QUESTION, model).clarification()).contains("张三", "李四");
        books("乙");
        assertThat(comparison.gather(run(6, false), QUESTION, model).clarification()).contains("未匹配");
        assertThat(comparison.gather(run(6, false), "比较《甲》和《甲》", model).clarification()).contains("同一本书");
        verifyNoInteractions(model, notes, rag);
    }

    @Test
    void bindsBothChoicesToOriginalQuestionAndRequeriesOnlyTheSelectedEditions() {
        books("甲", new Book(9, "甲", "冯", "原版.epub", "a"), new Book(10, "甲", "冯", "修订.epub", "b"));
        books("乙", new Book(20, "乙", "张三"), new Book(21, "乙", "李四"));
        var first = comparison.gather(run(6, false), QUESTION, model, 42L, null).pending();
        assertThat(first.choices()).containsExactly("1. 冯 · 原版.epub", "2. 冯 · 修订.epub");
        assertThat(first.resolve(QUESTION, "算了，换个问题")).isNull();
        assertThat(first.resolve(QUESTION, "第二本讲了什么？")).isNull();
        assertThat(comparison.gather(run(6, false), QUESTION, model, 43L, first.resolve(QUESTION, "算了"))
                .clarification()).contains("已取消");
        assertThat(comparison.gather(run(6, false), QUESTION, model, 43L, first.resolve(QUESTION, "作者是冯"))
                .pending().slot()).isZero();
        var second = comparison.gather(run(6, false), QUESTION, model, 43L, first.resolve(QUESTION, "第二个")).pending();
        assertThat(second.questionId()).isEqualTo(42L);
        assertThat(second.slot()).isOne();
        verifyNoInteractions(model, notes, rag);

        when(rag.retrieve(10L, "离别", 4, null)).thenReturn(List.of(passage(10)));
        when(rag.retrieve(20L, "离别", 4, null)).thenReturn(List.of(passage(20)));
        when(model.call(any(Prompt.class))).thenReturn(reply(BOTH));
        var run = run(6, false);
        var plan = comparison.gather(run, QUESTION, model, 44L, second.resolve(QUESTION, "作者是张三"));
        assertThat(plan.pending()).isNull();
        assertThat(comparison.answer(plan, run.registry.allEvidence()).outcome()).isEqualTo("COMPLETE");
        verify(rag).retrieve(10L, "离别", 4, null);
        verify(rag).retrieve(20L, "离别", 4, null);
        verifyNoMoreInteractions(rag);
    }

    @Test
    void performsFirstLookupsInParallelThenRetriesOnlyTheMissingSide() {
        RunState run = run(6, false);
        var barrier = new CyclicBarrier(2);
        when(rag.retrieve(10L, "离别", 4, null)).thenAnswer(inv -> {
            assertThat(UserContext.getUserId()).isEqualTo(7L);
            barrier.await(5, TimeUnit.SECONDS);
            return List.of(passage(10));
        });
        when(rag.retrieve(20L, "离别", 4, null)).thenAnswer(inv -> {
            barrier.await(5, TimeUnit.SECONDS);
            return List.of(passage(10)); // A result from the wrong book cannot fill B.
        });
        when(rag.retrieve(20L, "送行", 6, null)).thenReturn(List.of(passage(20)));
        when(model.call(any(Prompt.class))).thenReturn(reply("""
                {"support":[{"need":"A_TEXT","id":"A_TEXT_1","quote":"站台挥手"}],
                 "retry":[{"need":"A_TEXT","query":"不要重复"},{"need":"B_TEXT","query":"送行"}]}
                """), reply(BOTH));
        var plan = comparison.gather(run, QUESTION, model);
        assertThat(comparison.answer(plan, run.registry.allEvidence()).outcome()).isEqualTo("COMPLETE");
        assertThat(run.registry.allEvidence()).extracting(EvidenceItem::bookId).containsExactly(10L, 20L);
        assertThat(run.decisions).isEqualTo(2);
        assertThat(run.toolCalls).isEqualTo(3);
        verify(rag).retrieve(10L, "离别", 4, null);
        verify(rag).retrieve(20L, "离别", 4, null);
        verify(rag).retrieve(20L, "送行", 6, null);
        verifyNoMoreInteractions(rag);
        verifyNoInteractions(notes);
        var clipped = comparison.answer(plan, run.registry.allEvidence().subList(0, 1));
        assertThat(clipped.synthesize()).isFalse();
        assertThat(clipped.message()).contains("《乙》", "[C1]").doesNotContain("[C2]");
    }

    @Test
    void forgedQuotesWrongSlotsAndRepeatedQueriesDoNotTriggerSynthesis() {
        RunState run = run(6, false);
        when(rag.retrieve(10L, "离别", 4, null)).thenReturn(List.of(passage(10)));
        when(rag.retrieve(20L, "离别", 4, null)).thenReturn(List.of(passage(20)));
        when(model.call(any(Prompt.class))).thenReturn(reply("""
                {"support":[{"need":"A_TEXT","id":"A_TEXT_1","quote":"杜撰的句子"},
                            {"need":"B_TEXT","id":"A_TEXT_1","quote":"站台挥手"}],
                 "retry":[{"need":"B_TEXT","query":"离别"}]}
                """));
        var plan = comparison.gather(run, QUESTION, model);
        assertThat(comparison.answer(plan, run.registry.allEvidence()).outcome()).isEqualTo("ABSTAIN");
        assertThat(run.toolCalls).isEqualTo(2);
        verify(model, times(1)).call(any(Prompt.class));
    }

    @Test
    void distinguishesAnUnavailableBookAndNeverLetsNotesSubstituteForItsText() {
        RunState run = run(6, false);
        when(rag.retrieve(eq(10L), anyString(), eq(4), isNull())).thenReturn(List.of(passage(10)));
        when(rag.retrieve(eq(20L), anyString(), eq(4), isNull())).thenThrow(new IllegalStateException("unavailable"));
        when(notes.comparisonNotes(7, 20, "")).thenReturn(List.of(new EvidenceItem(null, EvidenceType.NOTE,
                9L, null, null, 20L, "乙", null, "我的感想", null, null)));
        when(model.call(any(Prompt.class))).thenReturn(reply("""
                {"support":[{"need":"A_TEXT","id":"A_TEXT_1","quote":"站台挥手"},
                            {"need":"B_NOTE","id":"B_NOTE_1","quote":"我的感想"}],"retry":[]}
                """));
        var plan = comparison.gather(run, "结合我的笔记，" + QUESTION, model);
        var answer = comparison.answer(plan, run.registry.allEvidence());
        assertThat(answer.synthesize()).isFalse();
        assertThat(answer.message()).contains("暂时无法核验", "个人记录", "[N1]");
    }

    @Test
    void noNotesKeepsTheTextComparisonButDisclosesTheMissingPersonalSource() {
        RunState run = run(6, false);
        when(rag.retrieve(eq(10L), anyString(), eq(4), isNull())).thenReturn(List.of(passage(10)));
        when(rag.retrieve(eq(20L), anyString(), eq(4), isNull())).thenReturn(List.of(passage(20)));
        when(model.call(any(Prompt.class))).thenReturn(reply(BOTH));
        var plan = comparison.gather(run, "结合我的笔记，" + QUESTION, model);
        var answer = comparison.answer(plan, run.registry.allEvidence());
        assertThat(answer.synthesize()).isTrue();
        assertThat(answer.outcome()).isEqualTo("PARTIAL");
        assertThat(answer.message()).contains("未找到相关个人记录");
        verify(notes).comparisonNotes(7, 10, "");
        verify(notes).comparisonNotes(7, 20, "");
    }

    @Test
    void duplicateEvidenceAfterRewriteDoesNotTriggerAnotherJudgment() {
        RunState run = run(6, false);
        when(rag.retrieve(eq(10L), anyString(), eq(4), isNull())).thenReturn(List.of(passage(10)));
        when(rag.retrieve(20L, "离别", 4, null)).thenReturn(List.of(passage(20)));
        when(rag.retrieve(20L, "告别", 6, null)).thenReturn(List.of(passage(20)));
        when(model.call(any(Prompt.class))).thenReturn(reply("""
                {"support":[{"need":"A_TEXT","id":"A_TEXT_1","quote":"站台挥手"}],
                 "retry":[{"need":"B_TEXT","query":"告别"}]}
                """));
        var plan = comparison.gather(run, QUESTION, model);
        assertThat(comparison.answer(plan, run.registry.allEvidence()).outcome()).isEqualTo("PARTIAL");
        assertThat(run.toolCalls).isEqualTo(3);
        verify(model).call(any(Prompt.class));
    }

    @Test
    void malformedAssessmentFailsClosedAndToolBudgetCapsTheFirstBatch() {
        var run = run(1, false);
        when(model.call(any(Prompt.class))).thenReturn(reply("not JSON"));
        var plan = comparison.gather(run, QUESTION, model);
        assertThat(run.toolCalls).isOne();
        assertThat(comparison.answer(plan, run.registry.allEvidence()).outcome()).isEqualTo("ABSTAIN");
        verify(rag).retrieve(10L, "离别", 4, null);
        verifyNoMoreInteractions(rag);
    }
}
