package com.readingagent.modules.readingagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.agent.graph.StepTrace;
import com.readingagent.modules.assistant.tool.ConceptGraphTool;
import com.readingagent.modules.assistant.tool.LibraryNoteSearchTool;
import com.readingagent.modules.assistant.tool.ReadingOverviewTool;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.model.RetrievedChunk;
import com.readingagent.modules.rag.service.RagRetrievalService;
import com.readingagent.modules.readingagent.context.GranularContextAssembler;
import com.readingagent.modules.readingagent.engine.ReadingAgentEngine;
import com.readingagent.modules.readingagent.engine.EntityRecall;
import com.readingagent.modules.readingagent.task.TaskRouter;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ReadingScope;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import com.readingagent.modules.readingagent.tool.ReaderActionProposalTools;
import com.readingagent.modules.readingagent.tool.ReaderKnowledgeTools;
import com.readingagent.modules.readingagent.tool.ReadingRetrievalTools;
import com.readingagent.modules.readingagent.tool.ScopeAwareToolBinder;
import com.readingagent.modules.retrieval.digest.ChapterDigestService;
import com.readingagent.modules.retrieval.service.LibraryPassageRetrievalService;
import com.readingagent.modules.retrieval.service.ReadingPositionResolver;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class ReadingAgentEngineTest {

    @Test
    void suppressesCrossSessionMemoryOnlyForSpoilerGuardedBookScopes() {
        ResolvedScope guarded = new ResolvedScope(
                1L, ScopeLevel.READ_SO_FAR, 10L, "局外人", 5, true, null, null, null,
                ZoneId.of("Asia/Shanghai"), UUID.randomUUID());
        ResolvedScope wholeBook = new ResolvedScope(
                1L, ScopeLevel.WHOLE_BOOK, 10L, "局外人", 5, false, null, null, null,
                ZoneId.of("Asia/Shanghai"), UUID.randomUUID());
        ResolvedScope library = new ResolvedScope(
                1L, ScopeLevel.LIBRARY, null, null, null, false, null, null, null,
                ZoneId.of("Asia/Shanghai"), UUID.randomUUID());

        assertThat(ReadingAgentEngine.crossSessionMemoryAllowed(guarded)).isFalse();
        assertThat(ReadingAgentEngine.crossSessionMemoryAllowed(wholeBook)).isTrue();
        assertThat(ReadingAgentEngine.crossSessionMemoryAllowed(library)).isTrue();
    }

    @Test
    void backgroundHintIsTurnLocalAndLeavesMixedQuestionsAndToolSchemasAlone() {
        ChatModel model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(textResponse("回答"));
        ReadingAgentEngine engine = buildEngine(model, mock(RagRetrievalService.class), mock(JdbcTemplate.class));
        ResolvedScope scope = new ResolvedScope(
                1L, ScopeLevel.WHOLE_BOOK, 10L, "局外人", null, false, null, null, null,
                ZoneId.of("Asia/Shanghai"), UUID.randomUUID());

        for (String question : List.of("这本书的时代背景是什么？", "这本书的时代背景跟我之前划的《西线无战事》笔记有什么共同点？")) {
            engine.execute(scope, 100L, new ReadingAgentRequest(null, UUID.randomUUID(), question, null, null),
                    List.of(), null);
        }

        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(2)).call(prompts.capture());
        Prompt background = prompts.getAllValues().getFirst();
        Prompt mixed = prompts.getAllValues().getLast();
        assertThat(background.getUserMessage().getText()).contains("<turn_hint>", "search_web");
        assertThat(mixed.getUserMessage().getText()).doesNotContain("<turn_hint>");
        assertThat(background.getSystemMessage().getText()).isEqualTo(mixed.getSystemMessage().getText())
                .doesNotContain("<turn_hint>");
        assertThat(background.getSystemMessage().getText()).contains("通识或推断");
        var backgroundTools = ((ToolCallingChatOptions) background.getOptions()).getToolCallbacks();
        var mixedTools = ((ToolCallingChatOptions) mixed.getOptions()).getToolCallbacks();
        assertThat(backgroundTools).extracting(ToolCallback::getToolDefinition)
                .containsExactlyElementsOf(mixedTools.stream().map(ToolCallback::getToolDefinition).toList());
        assertThat(backgroundTools).extracting(tool -> tool.getToolDefinition().name())
                .contains("search_notes_and_reflections", "explore_knowledge_graph");
    }

    @Test
    void libraryBackgroundAndPlotQuestionSkipsThePersonalGraph() {
        ChatModel model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(
                toolCallResponse(List.of(new ToolCall("graph-1", "function", "explore_knowledge_graph", "{}"))),
                textResponse("这两本书的时代背景和情节可以这样概括。"));
        ConceptGraphTool graph = mock(ConceptGraphTool.class);
        ReadingAgentEngine engine = buildEngine(model, mock(RagRetrievalService.class), mock(JdbcTemplate.class), graph);
        ResolvedScope scope = new ResolvedScope(
                1L, ScopeLevel.LIBRARY, null, null, null, false, null, null, null,
                ZoneId.of("Asia/Shanghai"), UUID.randomUUID(), true);
        ReadingAgentRequest request = new ReadingAgentRequest(
                null, scope.requestId(), "我书架的书有什么背景吗？情节是什么？", null, ReadingScope.library());
        List<StepTrace> emitted = new ArrayList<>();

        var result = engine.execute(scope, 100L, request, List.of(), emitted::add);

        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(2)).call(prompts.capture());
        assertThat(prompts.getAllValues().getFirst().getUserMessage().getText())
                .contains("<turn_hint>", "explore_knowledge_graph");
        var skipped = (ToolResponseMessage) prompts.getAllValues().getLast().getLastUserOrToolResponseMessage();
        assertThat(skipped.getResponses()).singleElement().satisfies(response -> {
            assertThat(response.id()).isEqualTo("graph-1");
            assertThat(response.responseData()).contains("Skipped");
        });
        verify(graph, never()).execute(any());
        assertThat(result.toolCalls()).isZero();
        assertThat(emitted).extracting(StepTrace::nodeName).doesNotContain("tool:explore_knowledge_graph");
        assertThat(String.join("", result.tokenStream().collectList().block())).contains("背景");
    }

    @Test
    void emptyBookReturnsAToolResponseWithoutQueryingNotesOrEmittingAStep() {
        ChatModel model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(
                toolCallResponse(List.of(new ToolCall("notes-1", "function", "search_notes_and_reflections", "{}"))),
                textResponse("本书还没有笔记。"));
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ReadingAgentEngine engine = buildEngine(model, mock(RagRetrievalService.class), jdbc);
        ResolvedScope scope = new ResolvedScope(
                1L, ScopeLevel.CHAPTER, 10L, "局外人", 2, true, 10, null, null,
                ZoneId.of("Asia/Shanghai"), UUID.randomUUID(), false, 0L, 30, 8);
        var request = new ReadingAgentRequest(null, scope.requestId(), "我的笔记有哪些？", null, null);
        List<StepTrace> emitted = new ArrayList<>();

        var result = engine.execute(scope, 100L, request, List.of(), emitted::add);

        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(2)).call(prompts.capture());
        assertThat(prompts.getAllValues().getFirst().getUserMessage().getText())
                .contains("bookNotes=\"0\"", "本书暂无个人划线，无需查个人笔记");
        var reply = (ToolResponseMessage) prompts.getValue().getLastUserOrToolResponseMessage();
        assertThat(reply.getResponses()).singleElement().satisfies(response -> {
            assertThat(response.id()).isEqualTo("notes-1");
            assertThat(response.responseData()).contains("无需重试");
        });
        verify(jdbc, never()).queryForList(contains("reader_memory_briefs"), eq(String.class), eq(1L));
        verifyNoMoreInteractions(jdbc);
        assertThat(result.toolCalls()).isZero();
        assertThat(result.registry().evidenceCount()).isZero();
        assertThat(emitted).extracting(StepTrace::nodeName).containsExactly("resolve_scope", "hydrate_context");
        assertThat(result.tokenStream().blockFirst()).isEqualTo("本书还没有笔记。");
    }

    @Test
    void multiRoundQueryRewriteRecoversFromInitialMissAndHydratesEvidence() {
        ChatModel chatModel = mock(ChatModel.class);
        RagRetrievalService rag = mock(RagRetrievalService.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(any(String.class), eq(String.class), any())).thenReturn(List.of());

        // Round 1 misses with misspelled/verbose name; Round 2 rewrites and hits!
        when(rag.findFirstMentions(eq(10L), eq("萨拉玛诺老头子"), eq(20), anyInt(), anyInt()))
                .thenReturn(List.of());
        when(rag.findFirstMentions(eq(10L), eq("萨拉玛诺"), eq(20), anyInt(), anyInt()))
                .thenReturn(List.of(new RetrievedChunk(
                        701L, 10L, "萨拉玛诺老头养了一条患皮肤病的老狗，每天早晚牵它散步。",
                        new SourceAnchor("第三章", 3, 12, "萨拉玛诺老头"), "BODY")));

        ChatResponse round1 = toolCallResponse(List.of(new ToolCall(
                "call-1", "function", "search_passages",
                "{\"query\":\"萨拉玛诺老头子\",\"mode\":\"FIRST_MENTION\"}")));
        ChatResponse round2 = toolCallResponse(List.of(new ToolCall(
                "call-2", "function", "search_passages",
                "{\"query\":\"萨拉玛诺\",\"mode\":\"FIRST_MENTION\"}")));
        ChatResponse round3Done = textResponse("已找到相关资料，准备回答。");

        when(chatModel.call(any(Prompt.class))).thenReturn(round1, round2, round3Done);
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(
                textResponse("萨拉玛诺老头养了一条患皮肤病的老狗，"),
                textResponse("每天早晚牵它散步。 [C1]")));

        ReadingAgentEngine engine = buildEngine(chatModel, rag, jdbc);
        ResolvedScope scope = new ResolvedScope(
                1L, ScopeLevel.SELECTION, 10L, "局外人", 3, true, 20, null, null,
                ZoneId.of("Asia/Shanghai"), UUID.randomUUID());
        ReadingAgentRequest req = new ReadingAgentRequest(
                null, scope.requestId(), "萨拉玛诺老头子是谁？", "WHO_IS_THIS", ReadingScope.library());

        var result = engine.execute(scope, 100L, req, List.of(), null);

        String answer = String.join("", result.tokenStream().collectList().block());
        assertThat(result.decisionRounds()).isEqualTo(2);
        assertThat(result.toolCalls()).isEqualTo(2);
        assertThat(result.registry().evidenceCount()).isEqualTo(1);
        assertThat(answer).contains("萨拉玛诺").contains("[C1]");
        verify(chatModel, times(2)).call(any(Prompt.class));
        verify(chatModel, times(1)).stream(any(Prompt.class));
    }

    @Test
    void guardedFactsNeverStreamDecisionTextWhenNoPassageWasRetrieved() {
        ChatModel model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(textResponse("以下是通识：未读答案。"));
        var engine = buildEngine(model, mock(RagRetrievalService.class), mock(JdbcTemplate.class));
        var scope = new ResolvedScope(1L, ScopeLevel.READ_SO_FAR, 10L, "书", 3, true, 9, null, null,
                ZoneId.of("UTC"), UUID.randomUUID());
        var request = new ReadingAgentRequest(null, scope.requestId(), "凶手是谁？", null, null);
        var result = engine.execute(scope, 100L, request, List.of(), null);
        assertThat(result.tokenStream().blockFirst()).contains("不能确认").doesNotContain("未读答案");
        verify(model, never()).stream(any(Prompt.class));
    }

    @Test
    void stopsAfterDirectLookupAndVerifiesBeforeEmittingEvenWhenFirstGenerationIsEmpty() {
        var model = mock(ChatModel.class);
        var rag = mock(RagRetrievalService.class);
        when(rag.retrieve(eq(10L), any(), eq(5), eq(9), any())).thenReturn(List.of(
                new RetrievedChunk(7L, 10L, "钥匙放在书桌上。", new SourceAnchor("章", 2, 5, "钥匙"), "BODY")));
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(textResponse(" ")),
                Flux.just(textResponse("钥匙放在书桌上。[C"), textResponse("1]\n未读谜底是蓝色。[C1]")));
        var engine = buildEngine(model, rag, mock(JdbcTemplate.class));
        var scope = new ResolvedScope(1L, ScopeLevel.READ_SO_FAR, 10L, "书", 3, true, 9, null, null,
                ZoneId.of("UTC"), UUID.randomUUID());
        var result = engine.execute(scope, 100L, new ReadingAgentRequest(
                null, scope.requestId(), "钥匙放在哪里？", null, null), List.of(), null);
        assertThat(result.tokenStream().collectList().block()).singleElement().asString()
                .contains("钥匙放在书桌上。", "[C1]", "其余部分").doesNotContain("谜底", "蓝色");
        assertThat(result.toolCalls()).isOne();
        assertThat(result.decisionRounds()).isZero();
        verify(model, never()).call(any(Prompt.class));
        verify(model, times(2)).stream(any(Prompt.class));
    }

    @Test
    void zeroToolDirectAnswerFastPathSkipsRedundantSecondModelCall() {
        ChatModel chatModel = mock(ChatModel.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(any(String.class), eq(String.class), any())).thenReturn(List.of());
        when(chatModel.call(any(Prompt.class))).thenReturn(textResponse("你好！随时可以问我任何关于在读书籍的问题。"));

        ReadingAgentEngine engine = buildEngine(chatModel, mock(RagRetrievalService.class), jdbc);
        ResolvedScope scope = new ResolvedScope(
                1L, ScopeLevel.LIBRARY, null, null, null, false, null, null, null,
                ZoneId.of("Asia/Shanghai"), UUID.randomUUID());
        ReadingAgentRequest req = new ReadingAgentRequest(null, scope.requestId(), "你好", null, ReadingScope.library());

        var result = engine.execute(scope, 100L, req, List.of(), null);
        String answer = String.join("", result.tokenStream().collectList().block());

        assertThat(result.toolCalls()).isZero();
        assertThat(answer).contains("你好");
        verify(chatModel, times(1)).call(any(Prompt.class));
        verify(chatModel, never()).stream(any(Prompt.class));
    }

    @Test
    void rejectsDisallowedToolOutsideActiveScopeWhitelist() {
        ChatModel chatModel = mock(ChatModel.class);
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(any(String.class), eq(String.class), any())).thenReturn(List.of());

        // LLM tries to call propose_plan_adjustment inside SELECTION scope (not permitted!)
        ChatResponse round1 = toolCallResponse(List.of(new ToolCall(
                "call-bad", "function", "propose_plan_adjustment", "{\"targetDailyMinutes\":60}")));
        ChatResponse round2 = textResponse("ok");
        when(chatModel.call(any(Prompt.class))).thenReturn(round1, round2);
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(textResponse("仅就当前选段为你解答。")));

        ReadingAgentEngine engine = buildEngine(chatModel, mock(RagRetrievalService.class), jdbc);
        ResolvedScope scope = new ResolvedScope(
                1L, ScopeLevel.SELECTION, 10L, "局外人", 2, true, 10, null, null,
                ZoneId.of("Asia/Shanghai"), UUID.randomUUID());
        ReadingAgentRequest req = new ReadingAgentRequest(null, scope.requestId(), "解释一下", null, ReadingScope.library());

        var result = engine.execute(scope, 100L, req, List.of(), null);
        assertThat(result.registry().actions()).isEmpty();
        assertThat(String.join("", result.tokenStream().collectList().block())).contains("当前选段");
    }

    @Test
    void formatsToolTraceSummariesInConciseChineseWithoutRawToolNames() {
        assertThat(ReadingAgentEngine.describeToolCall(new ToolCall(
                "1", "function", "search_passages", "{\"query\":\"雷蒙\",\"mode\":\"FIRST_MENTION\"}")))
                .isEqualTo("定位首次出场「雷蒙」");
        assertThat(ReadingAgentEngine.describeToolCall(new ToolCall(
                "2", "function", "read_chapter", "{\"spineIndex\":12}")))
                .isEqualTo("翻阅第 12 章");
        assertThat(ReadingAgentEngine.describeToolCall(new ToolCall(
                "3", "function", "explore_knowledge_graph", "{}")))
                .isEqualTo("浏览知识图谱");
        assertThat(ReadingAgentEngine.describeToolCall(new ToolCall(
                "4", "function", "search_web", "{\"query\":\"阿尔及利亚殖民史\"}")))
                .isEqualTo("联网搜索「阿尔及利亚殖民史」");
    }

    private ReadingAgentEngine buildEngine(ChatModel chatModel, RagRetrievalService rag, JdbcTemplate jdbc) {
        return buildEngine(chatModel, rag, jdbc, mock(ConceptGraphTool.class));
    }

    private ReadingAgentEngine buildEngine(
            ChatModel chatModel, RagRetrievalService rag, JdbcTemplate jdbc, ConceptGraphTool conceptGraphTool) {
        ScopeAwareToolBinder binder = new ScopeAwareToolBinder(
                new ReadingRetrievalTools(rag, mock(LibraryPassageRetrievalService.class),
                        mock(ChapterDigestService.class), jdbc),
                new ReaderKnowledgeTools(mock(LibraryNoteSearchTool.class), conceptGraphTool,
                        mock(ReadingOverviewTool.class), jdbc),
                new ReaderActionProposalTools(jdbc, Optional.empty()));
        return new ReadingAgentEngine(
                Optional.of(chatModel),
                binder,
                new GranularContextAssembler(new ObjectMapper()),
                mock(ReadingPositionResolver.class),
                jdbc, Optional.empty(), new TaskRouter(false, false, false), new EntityRecall(rag, new ObjectMapper()), null, 3, 6);
    }

    private static ChatResponse toolCallResponse(List<ToolCall> calls) {
        AssistantMessage message = AssistantMessage.builder()
                .content("")
                .properties(Map.of())
                .toolCalls(calls)
                .build();
        return new ChatResponse(List.of(new Generation(message)));
    }

    private static ChatResponse textResponse(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }
}
