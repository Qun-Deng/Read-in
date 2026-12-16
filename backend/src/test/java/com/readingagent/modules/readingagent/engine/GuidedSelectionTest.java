package com.readingagent.modules.readingagent.engine;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.model.RetrievedChunk;
import com.readingagent.modules.rag.service.RagRetrievalService;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import com.readingagent.modules.readingagent.model.SelectionAnchor;
import com.readingagent.modules.readingagent.task.TaskRouter;
import com.readingagent.modules.readingagent.task.TaskRouter.Task;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class GuidedSelectionTest {
    private final RagRetrievalService rag = mock(RagRetrievalService.class);
    private final ChatModel model = mock(ChatModel.class);
    private final EntityRecall recall = new EntityRecall(rag, new com.fasterxml.jackson.databind.ObjectMapper());
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final TaskRouter router = new TaskRouter(true, true, true);

    private ResolvedScope scope(String name, Integer max) {
        return new ResolvedScope(1L, ScopeLevel.SELECTION, 10L, "测试", 3, true, max,
                new SelectionAnchor(name, null, null, null), null, ZoneOffset.UTC, UUID.randomUUID());
    }

    private RunState state(Integer max, int tools) {
        return new RunState(scope("林舟", max), Task.ENTITY_RECALL,
                new RunBudget(Task.ENTITY_RECALL, 3, tools, cancelled::get, System.nanoTime() + 30_000_000_000L), null);
    }

    private ReadingAgentRequest request(String question, String hint) {
        return new ReadingAgentRequest(null, UUID.randomUUID(), question, hint, null);
    }

    @Test
    void honorsNaturalSelectionExplanationsButDoesNotLetHintsBypassLookup() {
        var selected = scope("山重水复疑无路", 8);
        assertThat(router.route(selected, request("为何诗人感到迷茫？", "EXPLAIN_SELECTION"), false).task())
                .isEqualTo(Task.EXPLAIN_SELECTION);
        for (var question : List.of("解释一下后文结局", "为何我的笔记里提到这句？", "这句是谁写的？")) {
            assertThat(router.route(selected, request(question, "EXPLAIN_SELECTION"), false).task())
                    .isEqualTo(Task.LEGACY);
        }
    }

    @Test
    void matchesReaderButtonsButRejectsConflictsAndHonoursIndependentFlags() {
        var scope = scope("林舟", 8);
        var who = request("「林舟」是谁（或指什么）？请结合上下文解释。", "WHO_IS_THIS");
        var explain = request("请结合前后文，解释「林舟」这段话的含义及其在当前章节中的作用。", "EXPLAIN_SELECTION");
        assertThat(router.route(scope, who, false).task()).isEqualTo(Task.ENTITY_RECALL);
        assertThat(router.route(scope, explain, false).task()).isEqualTo(Task.EXPLAIN_SELECTION);
        assertThat(new TaskRouter(false, true, false).route(scope, explain, false).task()).isEqualTo(Task.LEGACY);
        assertThat(new TaskRouter(true, false, false).route(scope, who, false).task()).isEqualTo(Task.LEGACY);
        assertThat(router.route(scope, request("林舟是谁？结合我的笔记", "WHO_IS_THIS"), false).task()).isEqualTo(Task.LEGACY);
        assertThat(router.route(scope, request("林舟是谁？", "SELECTION_QA"), false).task()).isEqualTo(Task.ENTITY_RECALL);
        assertThat(router.route(scope("小满", 8), who, false).task()).isEqualTo(Task.LEGACY);
    }

    @Test
    void routesEquivalentQuestionsWithoutSilentlyChangingScopeOrTarget() {
        var selected = scope("林舟", 8);
        var book = new ResolvedScope(1L, ScopeLevel.READ_SO_FAR, 10L, "测试", 3, true, 8,
                null, null, ZoneOffset.UTC, UUID.randomUUID());
        for (String question : List.of("林舟是谁？", "请问林舟是谁来着？", "「林舟」是什么人", "林舟的身份是什么？")) {
            var typed = router.route(book, request(question, null), false);
            assertThat(typed.task()).isEqualTo(Task.ENTITY_RECALL);
            assertThat(typed.subject()).isEqualTo("林舟");
            assertThat(router.route(selected, request(question, "SELECTION_QA"), false)).isEqualTo(typed);
        }
        assertThat(router.route(selected, request("这是谁？", null), false).subject()).isEqualTo("林舟");
        for (String hint : List.of("EXPLAIN_SELECTION", "SELECTION_QA", "")) {
            assertThat(router.route(selected, request("解释一下这句话", hint), false).task())
                    .isEqualTo(Task.EXPLAIN_SELECTION);
        }
        for (String mixed : List.of("小满是谁？", "林舟和小满是谁？", "林舟的老师是谁？", "林舟是谁，查我的笔记")) {
            assertThat(router.route(selected, request(mixed, "SELECTION_QA"), false).task()).isEqualTo(Task.LEGACY);
        }
        for (String mixed : List.of("主角是谁？", "林舟和小满是谁？", "林舟的老师是谁？", "这是谁？", "他是谁？")) {
            assertThat(router.route(book, request(mixed, null), false).task()).isEqualTo(Task.LEGACY);
        }
        assertThat(router.route(book, request("上次我们聊了什么？", null), false).task())
                .isEqualTo(Task.HISTORY_UNAVAILABLE);
        assertThat(router.route(book, request("上次我们聊了什么？", null), true).task()).isEqualTo(Task.LEGACY);
        assertThat(router.route(book, request("请回顾读过的内容", null), false).task()).isEqualTo(Task.LEGACY);
        assertThat(router.route(selected, request("林舟是谁？", "DRAFT_REFLECTION"), false).task()).isEqualTo(Task.LEGACY);
        var web = new ResolvedScope(1L, ScopeLevel.SELECTION, 10L, "测试", 3, true, 8,
                selected.selection(), null, ZoneOffset.UTC, UUID.randomUUID(), true);
        assertThat(router.route(web, request("林舟是谁？", null), false).task()).isEqualTo(Task.LEGACY);
    }

    private static ChatResponse response(String json) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(json))));
    }

    private static final String IDENTITY = """
            {"status":"IDENTITY","index":0,"name":"林舟","role":"管理员","quote":"管理员林舟"}
            """;

    @Test
    void filtersWrongBookNonBodyAndFutureHitsAndClipsTheCurrentChunk() {
        when(rag.findFirstMentions(10L, "林舟", 8, 2, 2)).thenReturn(List.of(
                hit(10L, 1, "FRONT_MATTER"), hit(11L, 2, "BODY"), hit(10L, 9, "BODY"), hit(10L, 8, "BODY")));
        when(model.call(any(Prompt.class))).thenAnswer(inv -> {
            assertThat(inv.<Prompt>getArgument(0).getUserMessage().getText())
                    .contains("管理员林舟").doesNotContain("后面的内容");
            return response(IDENTITY);
        });
        RunState run = state(8, 2);
        assertThat(recall.gather(run, "林舟", model)).isEqualTo(EntityRecall.Outcome.EXACT);
        assertThat(run.registry.allEvidence()).singleElement().satisfies(e -> assertThat(e.text()).isEqualTo("管理员林舟"));
        verify(model).call(any(Prompt.class));
    }

    private RetrievedChunk hit(long book, int index, String role) {
        return new RetrievedChunk((long) index, book, "管理员林舟，后面的内容", new SourceAnchor("第三章", 3, index, ""), role);
    }

    @Test
    void refusesUnknownPositionAndDoesNotConfuseUnavailableWithEmpty() {
        assertThat(recall.gather(state(null, 2), "林舟", model)).isEqualTo(EntityRecall.Outcome.NO_POSITION);
        verifyNoInteractions(rag);
        when(rag.findFirstMentions(10L, "林舟", 8, 2, 2)).thenThrow(new BusinessException(409, "Not indexed"));
        assertThat(recall.gather(state(8, 2), "林舟", model)).isEqualTo(EntityRecall.Outcome.UNAVAILABLE);
        verifyNoInteractions(model);
    }

    @Test
    void stopsOnToolExhaustionOrNoCandidateWithoutInventingAName() {
        assertThat(recall.gather(state(8, 1), "林舟", model)).isEqualTo(EntityRecall.Outcome.EMPTY);
        assertThat(recall.gather(state(9, 2), "林舟", model)).isEqualTo(EntityRecall.Outcome.EMPTY);
        verify(rag).findFirstMentions(10L, "林舟", 8, 2, 2);
        verify(rag).findFirstMentions(10L, "林舟", 9, 2, 2);
        verify(rag).findFirstMentions(10L, "林", 9, 2, 2);
        verifyNoMoreInteractions(rag);
        verifyNoInteractions(model);
    }

    private RetrievedChunk mention() {
        return new RetrievedChunk(1L, 10L, "林舟走进了房间。", new SourceAnchor("第一章", 1, 1, ""), "BODY");
    }

    @Test
    void onlyChecksNewVisibleWindowsAndKeepsMentionWhenTheIdentityIsStillUnknown() {
        when(rag.findFirstMentions(10L, "林舟", 8, 2, 2)).thenReturn(List.of(mention()));
        when(rag.retrieve(eq(10L), any(), eq(4), eq(8), any()))
                .thenReturn(List.of(mention(), hit(10L, 9, "BODY"), hit(11L, 2, "BODY")));
        // A valid-looking quote from a different source is not evidence.
        when(model.call(any(Prompt.class))).thenReturn(response(IDENTITY));
        var run = state(8, 2);
        assertThat(recall.gather(run, "林舟", model)).isEqualTo(EntityRecall.Outcome.MENTION);
        assertThat(run.decisions).isOne();
        assertThat(run.toolCalls).isEqualTo(2);
        assertThat(EntityRecall.Outcome.MENTION.answer("林舟", run.registry.allEvidence()))
                .contains("还不能确认身份", "林舟走进了房间", "[C1]").doesNotContain("管理员");
    }

    @Test
    void preservesAShortTitleWithoutUpgradingMentionToACertainIdentity() {
        var hit = new RetrievedChunk(4L, 10L, "读者小满", new SourceAnchor("第一章", 1, 4, ""), "BODY");
        when(rag.findFirstMentions(10L, "小满", 8, 2, 2)).thenReturn(List.of(hit));
        when(model.call(any(Prompt.class))).thenReturn(response("{\"status\":\"MENTION\"}"));
        var run = state(8, 2);
        var outcome = recall.gather(run, "小满", model);
        assertThat(outcome).isEqualTo(EntityRecall.Outcome.MENTION);
        assertThat(outcome.answer("小满", run.registry.allEvidence()))
                .contains("读者小满", "[C1]", "更多细节").doesNotContain("另一个称呼");
        assertThat(run.decisions).isOne();
    }

    @Test
    void retriesMissingIdentityRatherThanRewritingTheNameAndOnlyCitesTheVerifiedResult() {
        when(rag.findFirstMentions(10L, "林舟", 8, 2, 2)).thenReturn(List.of(mention()));
        when(rag.retrieve(eq(10L), eq("林舟 身份 职业 称谓"), eq(4), eq(8), any()))
                .thenReturn(List.of(mention(), hit(10L, 4, "BODY")));
        when(model.call(any(Prompt.class))).thenReturn(response("{\"status\":\"MENTION\"}"), response(IDENTITY));
        var run = state(8, 2);
        assertThat(recall.gather(run, "林舟", model)).isEqualTo(EntityRecall.Outcome.EXACT);
        assertThat(run.toolCalls).isEqualTo(2);
        assertThat(run.decisions).isEqualTo(2);
        assertThat(run.registry.allEvidence()).singleElement().satisfies(item -> {
            assertThat(item.chunkId()).isEqualTo(4L);
            assertThat(item.text()).isEqualTo("管理员林舟");
        });
    }

    @Test
    void plausibleNicknameIsNotConfirmationAndAmbiguousOrMalformedResultsDoNotCite() {
        when(rag.findFirstMentions(10L, "舟", 8, 2, 2)).thenReturn(List.of(hit(10L, 1, "BODY")));
        when(model.call(any(Prompt.class))).thenReturn(response(IDENTITY),
                response("{\"status\":\"AMBIGUOUS\"}"), response("bad response"));
        var run = state(8, 2);
        assertThat(recall.gather(run, "阿舟", model)).isEqualTo(EntityRecall.Outcome.CANDIDATE);
        assertThat(EntityRecall.Outcome.CANDIDATE.answer("阿舟", run.registry.allEvidence()))
                .contains("不能确定是同一个人", "管理员林舟", "[C1]");
        var conflict = state(8, 2);
        assertThat(recall.gather(conflict, "阿舟", model)).isEqualTo(EntityRecall.Outcome.CLARIFY);
        assertThat(conflict.registry.allEvidence()).isEmpty();
        var malformed = state(8, 2);
        assertThat(recall.gather(malformed, "阿舟", model)).isEqualTo(EntityRecall.Outcome.UNAVAILABLE);
        assertThat(malformed.registry.allEvidence()).isEmpty();
    }

    @Test
    void cancellationDuringLookupPreventsFurtherModelCalls() {
        when(rag.findFirstMentions(10L, "林舟", 8, 2, 2)).thenAnswer(inv -> {
            cancelled.set(true);
            return List.of();
        });
        assertThatThrownBy(() -> recall.gather(state(8, 2), "林舟", model)).isInstanceOf(CancellationException.class);
        verifyNoInteractions(model);
    }

    @Test
    void reservesBeforeParallelDispatchAndKeepsOneAnswerCall() {
        RunBudget budget = new RunBudget(Task.LEGACY, 3, 2, () -> false, System.nanoTime() + 1_000_000_000L);
        assertThat(budget.reserveTools(5)).isEqualTo(2);
        assertThat(budget.canDecide()).isFalse();
        RunBudget direct = new RunBudget(Task.EXPLAIN_SELECTION, 3, 6, () -> false, System.nanoTime() + 1_000_000_000L);
        assertThat(direct.canDecide()).isFalse();
        direct.reserveChat();
        assertThatThrownBy(direct::reserveChat).isInstanceOf(BusinessException.class);
        var expired = new RunBudget(Task.ENTITY_RECALL, 3, 2, () -> false, System.nanoTime() - 1);
        assertThatThrownBy(expired::reserveChat).isInstanceOf(BusinessException.class);
    }
}
