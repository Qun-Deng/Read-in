package com.readingagent.modules.readingagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.graph.AgentTraceRecorder;
import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.assistant.service.AssistantConversationStore;
import com.readingagent.modules.chat.service.ChatSessionService;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.readingagent.context.EvidenceRegistry;
import com.readingagent.modules.readingagent.engine.ReadingAgentEngine;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ReadingAgentResponseVO.TurnUsage;
import com.readingagent.modules.readingagent.model.ReadingScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import com.readingagent.modules.readingagent.service.AgentConversationStore;
import com.readingagent.modules.readingagent.service.AgentTurnRecovery;
import io.jsonwebtoken.Jwts;
import jakarta.servlet.AsyncEvent;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end integration test for {@code POST /api/agent/stream}:
 * verifies ReadingPositionResolver spoiler boundary enforcement, real SQL first-mention tool execution,
 * live CitationFilter stripping of forged citations, V27 message scope metadata persistence, and
 * idempotent requestId replay.
 */
@SpringBootTest(properties = "ai.rate-limit.max-requests-per-minute=50")
@AutoConfigureMockMvc
@Testcontainers
class ReadingAgentStreamIntegrationTest {
    private static final String MODEL = AgentCorpus.MODEL;
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
        registry.add("readingagent.routes.explain-selection", () -> AgentReplay.GUIDED);
        registry.add("readingagent.routes.entity-recall", () -> AgentReplay.GUIDED);
        registry.add("readingagent.routes.cross-book-compare", () -> AgentReplay.GUIDED);
        registry.add("readingagent.routes.direct-stats", () -> true);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired ReadingAgentEngine engine;
    @Autowired AgentConversationStore store;
    @Autowired AgentTurnRecovery recovery;
    @Autowired AgentTraceRecorder traces;
    @Autowired AssistantConversationStore librarySessions;
    @Autowired ChatSessionService chatSessions;
    @MockitoBean(name = "userScopedChatModel") ChatModel chatModel;
    @MockitoBean EmbeddingClient embeddingClient;

    @Test
    void countsOnlyTheLockedBooksNotesAndReflectionsAndNeverShortCircuitsLibraryScope() {
        long userId = jdbc.queryForObject("""
                INSERT INTO users (username, password_hash) VALUES (?, 'unused') RETURNING id
                """, Long.class, "reader_" + UUID.randomUUID());
        long bookId = seedBook(userId, "局外人");
        long otherBookId = seedBook(userId, "西线无战事");
        jdbc.update("INSERT INTO reading_notes (user_id, book_id, quote) VALUES (?, ?, 'other')", userId, otherBookId);
        var book = new ReadingScope(ScopeLevel.WHOLE_BOOK, bookId, null, false, null, null, null, null, null);
        var request = new ReadingAgentRequest(null, UUID.randomUUID(), "我的札记", null, book);
        assertThat(engine.resolveScope(userId, request, ZoneOffset.UTC).bookNotes()).isZero();

        jdbc.update("INSERT INTO reading_reflections (user_id, book_id, content) VALUES (?, ?, 'reflection')", userId, bookId);
        assertThat(engine.resolveScope(userId, request, ZoneOffset.UTC).bookNotes()).isEqualTo(1L);
        jdbc.update("INSERT INTO reading_notes (user_id, book_id, quote) VALUES (?, ?, 'quote')", userId, bookId);
        assertThat(engine.resolveScope(userId, request, ZoneOffset.UTC).bookNotes()).isEqualTo(2L);

        var library = new ReadingScope(ScopeLevel.LIBRARY, bookId, null, false, null, null, null, null, null);
        var mixed = new ReadingAgentRequest(null, UUID.randomUUID(), "跨书比较", null, library);
        assertThat(engine.resolveScope(userId, mixed, ZoneOffset.UTC).bookNotes()).isNull();
    }

    private JsonNode registerReader() throws Exception {
        String username = "agent_" + UUID.randomUUID().toString().substring(0, 8);
        mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", "password123"))))
                .andExpect(status().isOk());
        String loginBody = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", "password123"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(loginBody).path("data");
    }

    @Test
    void recoveryDistinguishesCommittedAbandonedDeletedAndUnrelatedTurns() throws Exception {
        long user = registerReader().path("userId").asLong();
        for (String scenario : List.of("committed", "failed", "cancelled", "abandoned", "deleted",
                "before-trace", "fresh", "unrelated")) {
            var id = UUID.randomUUID();
            var request = new ReadingAgentRequest(null, id, "回顾", null, ReadingScope.library());
            var scope = engine.resolveScope(user, request, ZoneOffset.UTC);
            var turn = store.startTurn(scope, request);
            Long run = "before-trace".equals(scenario) ? null
                    : traces.startRun(user, turn.sessionId(), id, "unrelated".equals(scenario) ? "ASSISTANT" : "READING_AGENT", "LIBRARY");
            if ("committed".equals(scenario)) store.complete(user, turn, "已完成", List.of(), List.of());
            if ("failed".equals(scenario)) store.fail(user, turn, "Transport failure");
            if ("cancelled".equals(scenario)) store.fail(user, turn, "Client disconnected");
            if ("deleted".equals(scenario)) jdbc.update("DELETE FROM chat_sessions WHERE id = ?", turn.sessionId());
            if ("unrelated".equals(scenario)) jdbc.update("UPDATE chat_messages SET agent_request_hash=NULL WHERE id=?", turn.questionId());
            if (!"fresh".equals(scenario)) {
                jdbc.update("UPDATE chat_messages SET updated_at=now()-interval '1 hour', agent_lease_until=now()-interval '1 minute' WHERE id=? AND status='PENDING'", turn.answerId());
                jdbc.update("UPDATE agent_runs SET created_at=now()-interval '1 hour' WHERE id=?", run);
            }
            recovery.reconcile();
            recovery.reconcile();
            switch (scenario) {
                case "committed" -> {
                    traces.finishRun(run, user, "LIBRARY", "FAILED", 0, 0, 0, 1, "late failure");
                    assertTurn(id, "COMPLETED", "COMPLETED");
                    assertThat(store.startTurn(scope, request).replayResponse().content()).isEqualTo("已完成");
                }
                case "cancelled" -> assertTurn(id, "FAILED", "CANCELLED");
                case "fresh", "unrelated" -> assertTurn(id, "PENDING", "RUNNING");
                case "deleted" -> assertThat(jdbc.queryForObject("SELECT status FROM agent_runs WHERE id=?", String.class, run))
                        .isEqualTo("FAILED");
                case "before-trace" -> assertThat(jdbc.queryForObject("SELECT status FROM chat_messages WHERE id=?",
                        String.class, turn.answerId())).isEqualTo("FAILED");
                default -> assertTurn(id, "FAILED", "FAILED");
            }
        }
        org.mockito.Mockito.verifyNoInteractions(chatModel, embeddingClient);
    }

    @Test
    void disconnectAfterCommitKeepsCompletedAnswerAndDoesNotRepeatOnRetry() throws Exception {
        var login = registerReader();
        String token = login.path("token").asText();
        var id = UUID.randomUUID();
        var payload = Map.<String, Object>of("question", "今天读了多久？", "requestId", id);
        var async = startStream(token, payload);
        org.awaitility.Awaitility.await().atMost(10, TimeUnit.SECONDS)
                .untilAsserted(() -> assertTurn(id, "COMPLETED", "COMPLETED"));
        async.complete();
        assertThat(performSse(token, payload)).contains("event:done", "direct-stats").doesNotContain("event:error");
        assertTurn(id, "COMPLETED", "COMPLETED");
        org.mockito.Mockito.verifyNoInteractions(chatModel, embeddingClient);
    }

    @Test
    void disconnectDuringPlanningSettlesTurnBeforeBlockedModelReturns() throws Exception {
        var login = registerReader();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(chatModel.call(any(Prompt.class))).thenAnswer(inv -> {
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
            return new ChatResponse(List.of(new Generation(new AssistantMessage("too late"))));
        });
        UUID id = UUID.randomUUID();
        try {
            var async = startStream(login.path("token").asText(), Map.of("question", "你好", "requestId", id));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            async.complete();
            assertTurn(id, "FAILED", "CANCELLED");
        } finally {
            release.countDown();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"before-token", "after-token", "timeout"})
    void abortedStreamsDisposeAndSettleExactlyOnce(String scenario) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(AgentReplay.GUIDED);
        var login = registerReader();
        String token = login.path("token").asText();
        long book = seedBook(login.path("userId").asLong(), "测试书");
        var id = UUID.randomUUID();
        var payload = Map.<String, Object>of("question", "解释这句话", "requestId", id,
                "intentHint", "EXPLAIN_SELECTION", "scope", Map.of("level", "SELECTION", "bookId", book,
                        "spineIndex", 1, "selection", Map.of("quote", "一段话")));
        var ready = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var never = Flux.<ChatResponse>never().doOnSubscribe(s -> ready.countDown()).doOnCancel(cancelled::countDown);
        when(chatModel.stream(any(Prompt.class))).thenReturn("after-token".equals(scenario)
                ? Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("partial"))))).concatWith(never)
                : never);
        var async = startStream(token, payload);
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        boolean timeout = "timeout".equals(scenario);
        if (timeout) {
            for (var listener : List.copyOf(async.getListeners())) listener.onTimeout(new AsyncEvent(async));
        }
        async.complete();
        assertThat(cancelled.await(5, TimeUnit.SECONDS)).isTrue();
        assertTurn(id, "FAILED", timeout ? "FAILED" : "CANCELLED");
        assertThat(performSse(token, payload)).contains("event:error", "410").doesNotContain("event:done");
        verify(chatModel, times(1)).stream(any(Prompt.class));
    }

    private MockAsyncContext startStream(String token, Map<String, Object> payload) throws Exception {
        var result = mvc.perform(post("/api/agent/stream")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                        .content(json.writeValueAsString(payload)))
                .andExpect(request().asyncStarted()).andReturn();
        return (MockAsyncContext) result.getRequest().getAsyncContext();
    }

    private void assertTurn(UUID id, String message, String run) {
        // Cancellation wakes the subscriber before the separate settlement transaction commits.
        org.awaitility.Awaitility.await().atMost(5, TimeUnit.SECONDS).untilAsserted(() ->
                assertThat(jdbc.queryForList("""
                SELECT a.status || ':' || r.status FROM chat_messages a
                JOIN agent_runs r ON r.user_id = a.user_id AND r.request_id = a.request_id
                WHERE a.request_id = ? AND a.role = 'ASSISTANT'
                """, String.class, id)).containsExactly(message + ":" + run));
    }

    @Test
    void onlyOneConcurrentRequestCanStartThePendingTurn() throws Exception {
        long user = jdbc.queryForObject("INSERT INTO users (username, password_hash) VALUES (?, 'unused') RETURNING id",
                Long.class, "reader_" + UUID.randomUUID());
        var request = new ReadingAgentRequest(null, UUID.randomUUID(), "你好", null, ReadingScope.library());
        var scope = engine.resolveScope(user, request, ZoneOffset.UTC);
        var barrier = new CyclicBarrier(2);
        Callable<Integer> start = () -> {
            barrier.await(5, TimeUnit.SECONDS);
            try {
                store.startTurn(scope, request);
                return 200;
            } catch (BusinessException error) {
                return error.getCode();
            }
        };
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(start);
            var second = executor.submit(start);
            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(200, 409);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM chat_sessions WHERE user_id = ?", Integer.class, user))
                .isEqualTo(1);
    }

    @Test
    void libraryHistoryPreservesTheVerifiedQuoteRatherThanTheBeginningOfTheChunk() throws Exception {
        long user = jdbc.queryForObject("INSERT INTO users (username, password_hash) VALUES (?, 'unused') RETURNING id",
                Long.class, "reader_" + UUID.randomUUID());
        long book = seedBook(user, "甲");
        long chunk = seedChunk(user, book, 0, 1, "开头", "BODY", "铺垫".repeat(100) + "站台挥手。");
        var request = new ReadingAgentRequest(null, UUID.randomUUID(), "比较《甲》和《乙》", null, ReadingScope.library());
        var scope = engine.resolveScope(user, request, ZoneOffset.UTC);
        var turn = store.startTurn(scope, request);
        var excerpt = new EvidenceRegistry().registerPassage(chunk, book, "甲", "开头", "站台挥手", 1, 0, "BODY");
        store.complete(user, turn, "《甲》的材料 [C1]", List.of(excerpt.item()), List.of());
        var reopened = librarySessions.conversation(user, turn.sessionId());
        assertThat(reopened.messages().getLast().citations().getFirst().excerpt()).isEqualTo("站台挥手");
    }

    @Test
    void replaysAndReopensOnlyTheVisiblePartOfACitedChunk() throws Exception {
        long user = jdbc.queryForObject("INSERT INTO users (username, password_hash) VALUES (?, 'unused') RETURNING id",
                Long.class, "reader_" + UUID.randomUUID());
        long book = seedBook(user, "回查");
        long chunk = seedChunk(user, book, 0, 1, "开头", "BODY", "管理员林舟，下一页的秘密。");
        var input = new ReadingScope(ScopeLevel.READ_SO_FAR, book, 1, true, null, null, 0, null, null);
        var request = new ReadingAgentRequest(null, UUID.randomUUID(), "林舟是谁？", null, input);
        var scope = engine.resolveScope(user, request, ZoneOffset.UTC);
        var turn = store.startTurn(scope, request);
        var evidence = new EvidenceRegistry().registerPassage(chunk, book, "回查", "开头", "管理员林舟", 1, 0, "BODY");
        var usage = new TurnUsage(12L, "sample", 100, 20, 120, null, 42L, true);
        store.complete(user, turn, "管理员 [C1]", List.of(evidence.item()), List.of(), usage, null);
        var replay = store.startTurn(scope, request).replayResponse();
        assertThat(replay.usage()).isEqualTo(usage);
        assertThat(replay.citations().getFirst().excerpt()).isEqualTo("管理员林舟");
        var reopened = UserContext.callAs(user, () -> chatSessions.getConversation(book, turn.sessionId()));
        assertThat(reopened.messages().getLast().usage()).isEqualTo(usage);
        assertThat(reopened.messages().getLast().citations().getFirst().excerpt()).isEqualTo("管理员林舟");
    }

    @Test
    void guardedHistoryRetainsCompletedPairsOnlyWhileTheirIndexedBoundaryIsValid() throws Exception {
        long user = jdbc.queryForObject("INSERT INTO users (username, password_hash) VALUES (?, 'unused') RETURNING id",
                Long.class, "reader_" + UUID.randomUUID());
        long book = seedBook(user, "回翻");
        long chunk = seedChunk(user, book, 0, 1, "开头", "BODY", "第一段包含一个已知人物。");
        var input = new ReadingScope(ScopeLevel.READ_SO_FAR, book, 1, true, null, "第一段包含一个已知人物", 0, null, null);
        var request = new ReadingAgentRequest(null, UUID.randomUUID(), "人物", null, input);
        var scope = engine.resolveScope(user, request, ZoneOffset.UTC);
        var turn = store.startTurn(scope, request);
        assertThat(store.history(scope, turn.sessionId(), Long.MAX_VALUE, 6)).isEmpty();
        store.complete(user, turn, "前文", List.of(), List.of());
        var expected = List.of(new HistoryMessage("USER", "人物"), new HistoryMessage("ASSISTANT", "前文"));
        assertThat(store.history(scope, turn.sessionId(), Long.MAX_VALUE, 6)).isEqualTo(expected);
        var rewind = new ReadingScope(ScopeLevel.READ_SO_FAR, book, 1, true, null, "第一段包含", 0, null, null);
        var earlier = engine.resolveScope(user, new ReadingAgentRequest(null, UUID.randomUUID(), "回翻", null, rewind),
                ZoneOffset.UTC);
        assertThat(store.history(earlier, turn.sessionId(), Long.MAX_VALUE, 6)).isEmpty();
        jdbc.update("DELETE FROM book_chunks WHERE id = ?", chunk);
        seedChunk(user, book, 0, 1, "开头", "BODY", "重建索引后的位置可能已改变。");
        assertThat(store.history(scope, turn.sessionId(), Long.MAX_VALUE, 6)).isEmpty();
        var whole = engine.resolveScope(user, new ReadingAgentRequest(null, UUID.randomUUID(), "回顾", null,
                new ReadingScope(ScopeLevel.WHOLE_BOOK, book, null, false, null, null, null, null, null)),
                ZoneOffset.UTC);
        assertThat(store.history(whole, turn.sessionId(), Long.MAX_VALUE, 6)).isEqualTo(expected);
    }

    @Test
    void directTotalsUseDistinctBooksAndDaysAndPersistZeroCostAcrossRetries() throws Exception {
        var login = registerReader();
        long user = login.path("userId").asLong();
        String token = login.path("token").asText();
        long book = seedBook(user, "甲");
        long other = seedBook(user, "乙");
        for (long id : List.of(book, book, other)) {
            jdbc.update("""
                    INSERT INTO reading_sessions(user_id, book_id, client_session_id, started_at, read_date, duration_seconds)
                    VALUES (?, ?, ?, now() - interval '2 days', current_date - 2, 600)
                    """, user, id, UUID.randomUUID());
        }
        Map<String, Object> payload = Map.of("requestId", UUID.randomUUID(), "question", "最近7天读了几本书？");
        String sse = performSse(token, payload);
        assertThat(sse).contains("event:done", "direct-stats", "2 本", "\"totalTokens\":0");
        long session = jdbc.queryForObject("SELECT id FROM chat_sessions WHERE user_id = ?", Long.class, user);
        var usage = librarySessions.conversation(user, session).messages().getLast().usage();
        assertThat(usage.totalTokens()).isZero();
        assertThat(performSse(token, payload)).contains("direct-stats", "2 本", "\"durationMs\":" + usage.durationMs());
        assertThat(performSse(token, Map.of("requestId", UUID.randomUUID(), "question", "近7天读了几次"))).contains("3 次");
        assertThat(performSse(token, Map.of("requestId", UUID.randomUUID(), "question", "累计读了几天"))).contains("1 天");
        org.mockito.Mockito.verifyNoInteractions(chatModel);
    }

    @Test
    void resumesBothAmbiguousTitlesInOrderAndRefusesChangedOrExpiredChoices() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(AgentReplay.GUIDED);
        var login = registerReader();
        long user = login.path("userId").asLong();
        String token = login.path("token").asText();
        seedBook(user, "甲");
        long second = seedBook(user, "甲");
        jdbc.update("UPDATE books SET author = '张三' WHERE id = ?", second);
        seedBook(user, "乙");
        long removed = seedBook(user, "乙");
        var first = UUID.randomUUID();
        Map<String, Object> payload = Map.of("requestId", first, "question", "比较《甲》和《乙》的离别");
        assertThat(performSse(token, payload)).contains("CLARIFY", "张三", "\"choices\"").doesNotContain("file_hash");
        long session = jdbc.queryForObject("SELECT id FROM chat_sessions WHERE user_id = ?", Long.class, user);
        assertThat(librarySessions.conversation(user, session).messages().getLast().choices().getLast()).contains("张三");
        assertThat(performSse(token, payload)).contains("\"choices\"");
        Map<String, Object> choose = Map.of("sessionId", session, "requestId", UUID.randomUUID(),
                "question", "第二个版本", "replyTo", first);
        assertThat(performSse(token, choose)).contains("《乙》有多个版本");
        assertThat(performSse(token, choose)).contains("《乙》有多个版本");
        assertThat(performSse(token, Map.of("sessionId", session, "requestId", UUID.randomUUID(),
                "question", "选第一本", "replyTo", first))).contains("event:error", "409");
        jdbc.update("DELETE FROM books WHERE id = ?", removed);
        assertThat(performSse(token, Map.of("sessionId", session, "requestId", UUID.randomUUID(),
                "question", "选第一本"))).contains("版本已变化").doesNotContain("\"choices\"");
        var last = UUID.randomUUID();
        assertThat(performSse(token, Map.of("sessionId", session, "requestId", last,
                "question", "比较《甲》和《乙》的离别"))).contains("CLARIFY");
        jdbc.update("UPDATE chat_messages SET updated_at = now() - interval '16 minutes' WHERE request_id = ?", last);
        assertThat(librarySessions.conversation(user, session).messages().getLast().choices()).isEmpty();
        assertThat(performSse(token, Map.of("sessionId", session, "requestId", UUID.randomUUID(),
                "question", "第二个", "replyTo", last))).contains("409");
        var fresh = UUID.randomUUID();
        assertThat(performSse(token, Map.of("sessionId", session, "requestId", fresh,
                "question", "比较《甲》和《乙》的离别"))).contains("CLARIFY");
        assertThat(performSse(token, Map.of("sessionId", session, "requestId", UUID.randomUUID(),
                "question", "第二个", "replyTo", fresh,
                "scope", Map.of("level", "LIBRARY", "allowExternalKnowledge", true)))).contains("409");
        assertThat(performSse(token, Map.of("sessionId", session, "requestId", UUID.randomUUID(),
                "question", "今天读了多久？"))).contains("direct-stats");
        assertThat(performSse(token, Map.of("sessionId", session, "requestId", UUID.randomUUID(),
                "question", "第二个", "replyTo", fresh))).contains("409");
        org.mockito.Mockito.verifyNoInteractions(chatModel, embeddingClient);
    }

    @Test
    void replayAgentBaseline() throws Exception {
        float[] vector = new float[1536];
        vector[0] = 1f;
        when(embeddingClient.modelName()).thenReturn(MODEL);
        when(embeddingClient.dimensions()).thenReturn(vector.length);
        when(embeddingClient.embed(any())).thenReturn(List.of(vector));
        JsonNode login = registerReader();
        long user = login.path("userId").asLong();
        var books = new AgentCorpus(jdbc, json).seed(user);

        new AgentReplay(json, chatModel, books)
                .run(payload -> performSse(login.path("token").asText(), payload));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM chat_message_citations
                WHERE user_id = ? AND citation_label IN ('C4', 'C99')
                """, Integer.class, user)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM reading_reflections WHERE user_id = ?",
                Integer.class, user)).isZero();
    }

    @Test
    void withoutAnAnchorOnlyCompletedChaptersAreAvailableEvenAtHighFractions() throws Exception {
        long user = registerReader().path("userId").asLong();
        long book = new AgentCorpus(jdbc, json).seed(user).get("A");
        var input = new ReadingScope(ScopeLevel.READ_SO_FAR, book, 2, true, 1.0, null, 999, null, null);
        var req = new ReadingAgentRequest(null, UUID.randomUUID(), "回顾", null, input);
        var scope = engine.resolveScope(user, req, ZoneOffset.UTC);
        assertThat(scope.maxChunkIndex()).isZero();
        assertThat(scope.effectiveMaxSpine()).isOne();
    }

    @Test
    void truncatedSelectionDoesNotCommitPartialTextOrReplayItAsACompleteAnswer() throws Exception {
        var login = registerReader();
        long user = login.path("userId").asLong();
        long book = seedBook(user, "长度");
        seedChunk(user, book, 0, 1, "一", "BODY", "窗前有一张木桌。");
        var reason = org.springframework.ai.chat.metadata.ChatGenerationMetadata.builder().finishReason("length").build();
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(
                new ChatResponse(List.of(new Generation(new AssistantMessage("一张尚未说完的"), reason)))));
        var id = UUID.randomUUID();
        var payload = Map.<String,Object>of("requestId", id, "question", "解释这句话", "intentHint", "EXPLAIN_SELECTION",
                "scope", Map.of("level","SELECTION","bookId",book,"spineIndex",1,
                        "selection",Map.of("quote","木桌"),"pageAnchorExcerpt","窗前有一张木桌"));
        String token = login.path("token").asText();
        assertThat(performSse(token, payload)).contains("event:token", "event:error", "422").doesNotContain("event:done");
        assertThat(jdbc.queryForObject("SELECT status FROM chat_messages WHERE user_id=? AND request_id=? AND role='ASSISTANT'",
                String.class, user, id)).isEqualTo("FAILED");
        assertThat(performSse(token, payload)).contains("event:error", "410").doesNotContain("event:done");
        verify(chatModel, times(1)).stream(any(Prompt.class));
    }

    @Test
    void explicitReflectionReservesTheCardStepEvenWithSixRequestedSearches() throws Exception {
        var login = registerReader();
        long user = login.path("userId").asLong();
        long book = seedBook(user, "雨后");
        seedChunk(user, book, 0, 1, "晴天", "BODY", "雨后太阳从云中出来。");
        var lookups = java.util.stream.IntStream.range(0,6).mapToObj(i -> new ToolCall(
                "lookup"+i,"function","read_chapter","{\"spineIndex\":1}")).toList();
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(
                AssistantMessage.builder().content("").toolCalls(lookups).build()))));
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(new ChatResponse(List.of(
                new Generation(new AssistantMessage("雨后见太阳。[C1]"))))));
        var payload = Map.<String,Object>of("requestId", UUID.randomUUID(), "question", "整理这段的札记草稿",
                "intentHint","DRAFT_REFLECTION", "scope", Map.of("level","READ_SO_FAR","bookId",book,
                        "spineIndex",1,"pageAnchorExcerpt","雨后太阳从云中出来。"));
        assertThat(performSse(login.path("token").asText(), payload))
                .contains("event:done","DRAFT_REFLECTION","\"toolCalls\":6").doesNotContain("event:error");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM reading_reflections WHERE user_id=?",Integer.class,user)).isZero();
    }

    @Test
    void resolvesSelectionInMiddleOfPageAndKeepsUnreadSuffixOutOfTheAnswerPrompt() throws Exception {
        var login = registerReader();
        long user = login.path("userId").asLong();
        long book = seedBook(user, "选文");
        String visible = "城东有一座小院。院里种着梅树，每年冬天都会开花。";
        seedChunk(user, book, 0, 1, "第一章", "BODY", visible + "不能进入模型的未读标记");
        when(chatModel.stream(any(Prompt.class))).thenAnswer(inv -> {
            String prompt = inv.<Prompt>getArgument(0).getUserMessage().getText();
            assertThat(prompt).contains("院里种着梅树", "C1").doesNotContain("未读标记");
            return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("梅树是院中的植物。[C1]")))));
        });
        for (boolean fromReader : List.of(true, false)) {
            var selection = new HashMap<String, String>();
            selection.put("quote", "梅树");
            if (fromReader) selection.put("beforeContext", "城东有一座小院。院里种着");
            var scope = Map.of("level", "SELECTION", "bookId", book, "spineIndex", 1,
                    "pageAnchorExcerpt", fromReader ? "城东有一座小院。院里种着梅树" : visible,
                    "selection", selection);
            var result = performSse(login.path("token").asText(), Map.of("requestId", UUID.randomUUID(),
                    "scope", scope, "question", "解释这句话", "intentHint", "EXPLAIN_SELECTION"));
            assertThat(result).contains("event:done", "[C1]").doesNotContain("未读标记");
        }
    }

    @Test
    void chapterUsesContiguousTitleWithinSpineAndRejectsPriorChapterFallback() throws Exception {
        var login = registerReader();
        long user = login.path("userId").asLong();
        long book = seedBook(user, "合订");
        seedChunk(user, book, 0, 1, "旧章", "BODY", "前章禁止");
        seedChunk(user, book, 1, 2, "重复标题", "BODY", "重名禁止");
        seedChunk(user, book, 2, 2, "插曲", "BODY", "同文件禁止");
        seedChunk(user, book, 3, 2, "重复标题", "BODY", "当前章节开头");
        seedChunk(user, book, 4, 2, "重复标题", "BODY", "这一页的最后一句。后文禁止");
        var input = new ReadingScope(ScopeLevel.CHAPTER, book, 2, false, null, "这一页的最后一句。", null, null, null);
        var request = new ReadingAgentRequest(null, UUID.randomUUID(), "请回顾当前章节", null, input);
        var scope = engine.resolveScope(user, request, ZoneOffset.UTC);
        assertThat(scope.spoilerGuard()).isTrue();
        assertThat(scope.chapterStart()).isEqualTo(3);
        var calls = AssistantMessage.builder().content("").toolCalls(List.of(
                new ToolCall("prev", "function", "read_chapter", "{\"spineIndex\":1}"),
                new ToolCall("now", "function", "read_chapter", "{\"spineIndex\":2}"),
                new ToolCall("find", "function", "search_passages", "{\"query\":\"禁止\"}"))).build();
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(calls))),
                new ChatResponse(List.of(new Generation(new AssistantMessage("done")))));
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(new ChatResponse(List.of(
                new Generation(new AssistantMessage("{\"status\":\"INSUFFICIENT\",\"claims\":[]}"))))));
        var execution = engine.execute(scope, 1L, request, List.of(), null);
        assertThat(execution.registry().allEvidence()).extracting(item -> item.text())
                .containsExactlyInAnyOrder("当前章节开头", "这一页的最后一句。");
        var missing = new ReadingScope(ScopeLevel.CHAPTER, book, 2, true, null, null, null, null, null);
        assertThat(engine.resolveScope(user, new ReadingAgentRequest(null, UUID.randomUUID(), "回顾", null, missing),
                ZoneOffset.UTC).hasNoVerifiedText()).isTrue();
    }

    @Test
    void guardedToolsClipTheSameChunkBeforePlanningAnswerAndReplayButWholeBookCanReadIt() throws Exception {
        var login = registerReader();
        long user = login.path("userId").asLong();
        String token = login.path("token").asText();
        long book = seedBook(user, "边界");
        seedChunk(user, book, 0, 1, "入夜", "BODY", "管理员林舟敲了门。同块未读标记");
        seedChunk(user, book, 1, 1, "入夜", "BODY", "同章未读标记");
        seedChunk(user, book, 2, 2, "次日", "BODY", "后章未读标记");
        jdbc.update("INSERT INTO reading_notes (user_id,book_id,quote,cfi) VALUES (?,?,'同章未读批注','epubcfi(/6/2!/4/9:0)')",
                user, book);
        var calls = AssistantMessage.builder().content("").toolCalls(List.of(
                new ToolCall("ch", "function", "read_chapter", "{\"spineIndex\":1}"),
                new ToolCall("n", "function", "search_notes_and_reflections", "{\"query\":\"批注\"}"),
                new ToolCall("fm", "function", "search_passages", "{\"query\":\"林舟\",\"mode\":\"FIRST_MENTION\"}")))
                .build();
        var prompts = new StringBuilder();
        var rounds = new java.util.concurrent.atomic.AtomicInteger();
        when(chatModel.call(any(Prompt.class))).thenAnswer(inv -> {
            prompts.append(inv.<Prompt>getArgument(0).getInstructions());
            var next = rounds.getAndIncrement() % 2 == 0 ? calls : new AssistantMessage("done");
            return new ChatResponse(List.of(new Generation(next)));
        });
        when(chatModel.stream(any(Prompt.class))).thenAnswer(inv -> {
            prompts.append(inv.<Prompt>getArgument(0).getInstructions());
            return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("管理员 [C1]")))));
        });
        var guarded = Map.<String, Object>of("requestId", UUID.randomUUID(), "question", "林舟和我的批注",
                "scope", Map.of("level", "READ_SO_FAR", "bookId", book, "spineIndex", 1,
                        "pageAnchorExcerpt", "管理员林舟敲了门", "maxChunkIndex", 99, "chapterFraction", 1.0));
        String body = performSse(token, guarded);
        assertThat(prompts.toString()).contains("管理员林舟敲了门").doesNotContain("未读标记", "未读批注");
        assertThat(body).contains("event:done", "管理员林舟敲了门").doesNotContain("未读标记", "未读批注");
        assertThat(performSse(token, guarded)).contains("管理员林舟敲了门").doesNotContain("未读标记", "未读批注");
        prompts.setLength(0);
        assertThat(performSse(token, Map.of("requestId", UUID.randomUUID(), "question", "林舟和我的批注",
                "scope", Map.of("level", "WHOLE_BOOK", "bookId", book)))).contains("event:done");
        assertThat(prompts.toString()).contains("同块未读标记", "同章未读标记", "同章未读批注");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void linkedReadingUsesOnlyApprovedMaterialAndSavesOneConfirmedDraft(boolean cancelFirst) throws Exception {
        var login = registerReader();
        String token = login.path("token").asText();
        long user = login.path("userId").asLong();
        var books = new AgentCorpus(jdbc, json).seed(user);
        long a = books.get("A"), b = books.get("B");
        var sourceId = UUID.randomUUID();
        var req = new ReadingAgentRequest(null, sourceId, "林舟是谁？", "WHO_IS_THIS",
                new ReadingScope(ScopeLevel.READ_SO_FAR, a, 2, true, null, "读者小满在书上写道", null, null, null));
        var scope = engine.resolveScope(user, req, ZoneOffset.UTC);
        var turn = store.startTurn(scope, req);
        long chunk = jdbc.queryForObject("SELECT id FROM book_chunks WHERE book_id=? AND chunk_index=0", Long.class, a);
        var origin = new EvidenceRegistry().registerPassage(chunk, a, "夜间图书馆", "夜间的书架", "管理员林舟说", 1, 0, "BODY");
        store.complete(user, turn, "林舟是管理员 [C1]", List.of(origin.item()), List.of());
        jdbc.update("UPDATE books SET reading_status='READING' WHERE id=?", b);
        jdbc.update("UPDATE reading_notes SET quote='管理员林舟',content='私密评论不发给模型' WHERE book_id=?", a);
        float[] vector = new float[1536];
        vector[0] = 1;
        when(embeddingClient.modelName()).thenReturn(MODEL);
        when(embeddingClient.embed(any())).thenReturn(List.of(vector));
        var discovery = new HashMap<String, Object>();
        discovery.put("question", "其他书里有类似的观点吗？");
        discovery.put("requestId", UUID.randomUUID());
        discovery.put("scope", Map.of("level", "LIBRARY"));
        var link = new HashMap<String, Object>();
        link.put("sourceBookId", a);
        link.put("originRequestId", sourceId);
        link.put("step", "DISCOVER");
        discovery.put("readingLink", link);
        assertThat(performSse(token, discovery)).contains("event:error", "400");
        link.put("allowShelf", true);
        link.put("sourceBookId", b);
        assertThat(performSse(token, discovery)).contains("event:error", "409");
        link.put("sourceBookId", a);
        discovery.put("scope", Map.of("level", "READ_SO_FAR", "bookId", a, "spineIndex", 2));
        assertThat(performSse(token, discovery)).contains("event:error", "400");
        discovery.put("scope", Map.of("level", "LIBRARY"));
        verify(chatModel, times(0)).call(any(Prompt.class));
        verify(chatModel, times(0)).stream(any(Prompt.class));
        var prompts = new java.util.ArrayList<String>();
        when(chatModel.call(any(Prompt.class))).thenAnswer(inv -> {
            String input = inv.<Prompt>getArgument(0).getUserMessage().getText();
            prompts.add(input);
            var payload = json.readTree(input);
            String result;
            if (payload.has("candidates")) {
                var candidates = payload.get("candidates");
                int selected = -1;
                for (int i=0; i<candidates.size(); i++) {
                    if (candidates.get(i).asText().contains("阅读节奏")) selected = i;
                }
                result = """
                        {"matches":[{"index":0,"quote":"伪造的引文","reason":"无效"},
                          {"index":%d,"quote":"真正有效的阅读节奏，往往来自重复。","reason":"关于如何阅读"}]}
                        """.formatted(selected);
            } else if (payload.has("first")) {
                result = "{\"common\":\"阅读的过程\",\"difference\":\"角度不同\"}";
            } else {
                result = "{\"topic\":\"阅读节奏\"}";
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(result))));
        });
        String first = performSse(token, discovery);
        assertThat(first).contains("event:done", "LINKED_READING", "管理员林舟说", "真正有效的阅读节奏")
                .doesNotContain("伪造的引文", "紫色邮票", "私密评论");
        assertThat(prompts).hasSize(2).allSatisfy(input -> assertThat(input).contains("管理员林舟说")
                .doesNotContain("书架并不替我们", "银色钥匙", "紫色邮票", "私密评论"));
        var firstDone = doneEvent(first);
        long session = firstDone.required("sessionId").asLong();
        assertThat(session).isNotEqualTo(turn.sessionId());
        var next = new HashMap<>(discovery);
        next.put("sessionId", session);
        next.put("replyTo", discovery.get("requestId"));
        next.put("requestId", UUID.randomUUID());
        next.put("question", "结合我的划线比较一下");
        link.put("step", "COMPARE");
        link.put("useHighlights", true);
        link.put("targetBookId", 999999);
        assertThat(performSse(token, next)).contains("event:error", "409");
        link.put("targetBookId", b);
        String comparison = performSse(token, next);
        assertThat(comparison).contains("相似处", "角度不同", "[C1]", "[C2]", "[N1]").doesNotContain("私密评论");
        assertThat(prompts.getLast()).contains("管理员林舟", "真正有效的阅读节奏").doesNotContain("私密评论");
        var draft = new HashMap<>(next);
        draft.put("requestId", UUID.randomUUID());
        draft.put("question", "整理成札记");
        link.put("step", "DRAFT");
        assertThat(performSse(token, draft)).contains("event:error", "409");
        draft.put("replyTo", next.get("requestId"));
        String answer = performSse(token, draft);
        assertThat(answer).contains("DRAFT_REFLECTION", "角度不同");
        assertThat(performSse(token, draft)).contains("DRAFT_REFLECTION");
        assertThat(prompts).hasSize(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM reading_reflections WHERE user_id=?", Integer.class, user)).isZero();
        var action = doneEvent(answer).required("actions").get(0);
        var confirm = Map.of("type","DRAFT_REFLECTION","payload",action.required("payload"),
                "requestId",draft.get("requestId"),"actionIndex",0);
        if (cancelFirst) {
            mvc.perform(post("/api/agent/links/{id}/close", session).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                    .andExpect(status().isOk());
            mvc.perform(post("/api/agent/proposals/confirm").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(confirm)))
                    .andExpect(status().isConflict());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM reading_reflections WHERE user_id=?", Integer.class, user)).isZero();
            return;
        }
        for (int i=0; i<2; i++) {
            mvc.perform(post("/api/agent/proposals/confirm").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(confirm)))
                    .andExpect(status().isOk());
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM reading_reflections WHERE user_id=? AND book_id=?",
                Integer.class, user, a)).isOne();
        mvc.perform(post("/api/agent/links/{id}/close", session).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk());
        assertThat(performSse(token, draft)).contains("event:error", "409").doesNotContain("DRAFT_REFLECTION");
        assertThat(store.history(scope, turn.sessionId(), Long.MAX_VALUE, 6)).extracting(HistoryMessage::content)
                .containsExactly("林舟是谁？", "林舟是管理员 [C1]");
    }

    private JsonNode doneEvent(String body) throws Exception {
        return json.readTree(body.split("event:done\\s+data:")[1].split("\\R")[0]);
    }

    @Test
    void unreferencedSelectionMustMatchTheVisiblePrefixAndAnEmptyShelfSkipsModels() throws Exception {
        var login = registerReader();
        String token = login.path("token").asText();
        long user = login.path("userId").asLong();
        var books = new AgentCorpus(jdbc, json).seed(user);
        UUID origin = UUID.randomUUID();
        String quote = "读者小满在书上写道";
        var input = new ReadingScope(ScopeLevel.SELECTION, books.get("A"), 2, true, null, quote, null,
                new com.readingagent.modules.readingagent.model.SelectionAnchor(quote, null, null, null), null);
        var request = new ReadingAgentRequest(null, origin, "解释一下", "EXPLAIN_SELECTION", input);
        var turn = store.startTurn(engine.resolveScope(user, request, ZoneOffset.UTC), request);
        store.complete(user, turn, "只是解释，不是原文", List.of(), List.of());
        var link = Map.of("sourceBookId", books.get("A"), "step", "DISCOVER", "originRequestId", origin, "allowShelf", true);
        var body = new HashMap<String, Object>(Map.of("requestId", UUID.randomUUID(), "question", "类似观点",
                "scope", Map.of("level", "LIBRARY"), "readingLink", link));
        assertThat(performSse(token, body)).contains("没有另一本已读");
        jdbc.update("UPDATE chat_messages SET selection_quote='银色钥匙' WHERE id=?", turn.questionId());
        body.put("requestId", UUID.randomUUID());
        assertThat(performSse(token, body)).contains("无法在已读正文中核对").doesNotContain("银色钥匙");
        jdbc.update("UPDATE chat_messages SET updated_at=now()-interval '1 hour' WHERE id=?", turn.answerId());
        body.put("requestId", UUID.randomUUID());
        assertThat(performSse(token, body)).contains("event:error", "409");
        verify(chatModel, times(0)).call(any(Prompt.class));
        verify(chatModel, times(0)).stream(any(Prompt.class));
        verify(embeddingClient, times(0)).embed(any());
    }

    @Test
    void recapUsesOnlyVisibleBodyAndVerifiedEarlierHighlightsWithNoHistoryOrPlanning() throws Exception {
        var login = registerReader();
        long user = login.path("userId").asLong();
        String token = login.path("token").asText();
        long book = new AgentCorpus(jdbc, json).seed(user).get("A");
        jdbc.update("UPDATE reading_notes SET quote='书架并不替我们保存答案',content='批注含有后文秘密' WHERE user_id=?", user);
        jdbc.update("INSERT INTO reading_notes (user_id,book_id,quote,cfi) VALUES (?,?,'读者小满','epubcfi(/6/4!/4/2:0)')",
                user, book);
        var payload = Map.<String, Object>of("requestId", UUID.randomUUID(), "question", "回顾前文",
                "intentHint", "RESUME_READING", "scope", Map.of("level", "READ_SO_FAR", "bookId", book,
                        "spineIndex", 2, "pageAnchorExcerpt", "读者小满在书上写道"));
        when(chatModel.stream(any(Prompt.class))).thenAnswer(inv -> {
            String input = inv.<Prompt>getArgument(0).getUserMessage().getText();
            assertThat(input).contains("管理员林舟", "读者小满在书上写道", "N1")
                    .doesNotContain("N2", "批注含有后文秘密", "记忆归档", "银色钥匙", "紫色邮票");
            return Flux.just(new ChatResponse(List.of(new Generation(
                    new AssistantMessage("此前林舟在谈书架 [C1]。你的划线 [N1]")))));
        });
        String body = performSse(token, payload);
        assertThat(body).contains("event:done", "RESUME_READING", "书架并不替我们保存答案", "[N1]")
                .doesNotContain("批注含有后文秘密", "银色钥匙", "紫色邮票");
        assertThat(performSse(token, payload)).contains("event:done", "[N1]").doesNotContain("批注含有后文秘密");
        verify(chatModel, times(1)).stream(any(Prompt.class));
        verify(chatModel, times(0)).call(any(Prompt.class));
        org.mockito.Mockito.verifyNoInteractions(embeddingClient);
    }

    @Test
    void recapAtChapterStartWithoutNotesUsesOnlyCompletedBodySections() throws Exception {
        var login = registerReader();
        long user = login.path("userId").asLong();
        long book = seedBook(user, "测试书");
        seedChunk(user, book, 0, 1, "导言", "FRONT_MATTER", "导言剧透。");
        seedChunk(user, book, 1, 2, "起点", "BODY", "他在雨中走进了图书馆。");
        seedChunk(user, book, 2, 3, "转折", "BODY", "尚未读到的转折。");
        when(chatModel.stream(any(Prompt.class))).thenAnswer(inv -> {
            String input = inv.<Prompt>getArgument(0).getUserMessage().getText();
            assertThat(input).contains("雨中走进了图书馆").doesNotContain("导言剧透", "尚未读到", "N1");
            return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("他走进图书馆 [C1]")))));
        });
        var body = performSse(login.path("token").asText(), Map.of("requestId", UUID.randomUUID(),
                "intentHint", "RESUME_READING", "question", "回顾断点之前", "scope",
                Map.of("level", "READ_SO_FAR", "bookId", book, "spineIndex", 3, "chapterFraction", 1.0)));
        assertThat(body).contains("event:done", "[C1]").doesNotContain("导言剧透", "尚未读到", "N1");
        verify(chatModel, times(1)).stream(any(Prompt.class));
        verify(chatModel, times(0)).call(any(Prompt.class));
    }

    @Test
    void recapWithoutPositionOrWithBroadenedScopeCannotCallModel() throws Exception {
        var login = registerReader();
        long book = new AgentCorpus(jdbc, json).seed(login.path("userId").asLong()).get("A");
        String token = login.path("token").asText();
        for (String level : List.of("READ_SO_FAR", "WHOLE_BOOK", "LIBRARY")) {
            String body = performSse(token, Map.of("requestId", UUID.randomUUID(), "intentHint", "RESUME_READING",
                    "question", "回顾前文", "scope", Map.of("bookId", book, "level", level, "spineIndex", 1)));
            if (level.equals("READ_SO_FAR")) assertThat(body).contains("event:done", "暂时找不到");
            else assertThat(body).contains("event:error", "400");
        }
        org.mockito.Mockito.verifyNoInteractions(chatModel, embeddingClient);
    }

    @Test
    void typedAndSelectedNamesUseTheSameGuardedEvidenceAndReplayWithoutGeneration() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(AgentReplay.GUIDED);
        var login = registerReader();
        String token = login.path("token").asText();
        long book = new AgentCorpus(jdbc, json).seed(login.path("userId").asLong()).get("A");
        when(chatModel.call(any(Prompt.class))).thenAnswer(inv -> {
            String input = inv.<Prompt>getArgument(0).getUserMessage().getText();
            assertThat(input).contains("管理员林舟").doesNotContain(AgentCorpus.UNREAD);
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    {"status":"IDENTITY","index":0,"name":"林舟","role":"管理员","quote":"管理员林舟"}
                    """))));
        });
        for (String mode : List.of("typed", "SELECTION_QA", "WHO_IS_THIS")) {
            var payload = new HashMap<String, Object>();
            payload.put("requestId", UUID.randomUUID());
            payload.put("question", "typed".equals(mode) ? "请问林舟是谁来着？" : "「林舟」是谁？");
            var scope = new HashMap<String, Object>();
            scope.put("level", "typed".equals(mode) ? "READ_SO_FAR" : "SELECTION");
            scope.put("bookId", book);
            scope.put("spineIndex", 2);
            scope.put("pageAnchorExcerpt", "读者小满在书上写道");
            if (!"typed".equals(mode)) {
                scope.put("selection", Map.of("quote", "林舟", "afterContext", "选区后的未读标记"));
                payload.put("intentHint", mode);
            }
            payload.put("scope", scope);
            assertThat(performSse(token, payload)).contains("ENTITY_RECALL", "EXACT", "管理员林舟", "[C1]")
                    .doesNotContain(AgentCorpus.UNREAD);
            assertThat(performSse(token, payload)).contains("event:done", "管理员林舟", "[C1]")
                    .doesNotContain(AgentCorpus.UNREAD);
        }
        verify(chatModel, times(3)).call(any(Prompt.class));
        verify(chatModel, times(0)).stream(any(Prompt.class));
    }

    @Test
    void streamsSpoilerSafeSelectionAnswerPersistsScopeMetadataAndReplaysIdempotently() throws Exception {
        JsonNode loginData = registerReader();
        long userId = loginData.path("userId").asLong();
        String token = loginData.path("token").asText();

        Long bookId = seedBook(userId, "局外人");
        Long firstChunk = seedChunk(userId, bookId, 0, 1, "第一章", "BODY",
                "萨拉玛诺老头住在同层，每天牵着老狗出门散步。");
        seedChunk(userId, bookId, 1, 2, "第二章", "BODY",
                "今天天气晴朗，我在阳台上看见萨拉玛诺走过街道。");
        seedChunk(userId, bookId, 2, 3, "第三章", "BODY",
                "剧透内容：后来萨拉玛诺的老狗彻底失踪了。");

        jdbc.update("""
                INSERT INTO reader_memory_briefs (user_id, version, content_md, token_count)
                VALUES (?, 1, '## 显式偏好\n- 回答简明扼要', 20)
                """, userId);

        var plan = new AssistantMessage("""
                {"standalone":"萨拉玛诺第一次在哪里出现？","subjects":["萨拉玛诺"],"anchor":"",
                 "relation":"FIRST_MENTION","needs":[{"aspect":"首次出现","query":"萨拉玛诺"}]}
                """);
        var review = new AssistantMessage("""
                {"checks":[{"index":1,"grounded":true,"relevant":true,"safe":true,"complete":true}]}
                """);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(plan))))
                .thenReturn(new ChatResponse(List.of(new Generation(review))));
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(new ChatResponse(List.of(
                new Generation(new AssistantMessage("""
                {"status":"SUPPORTED","claims":[
                  {"need":1,"kind":"FACT","text":"萨拉玛诺老头住在同层","ids":["C1:S1"]},
                  {"need":1,"kind":"FACT","text":"彻底失踪","ids":["C99:S1"]}]}
                """))))));

        UUID requestId = UUID.randomUUID();
        Map<String, Object> payload = Map.of(
                "requestId", requestId.toString(),
                "question", "萨拉玛诺第一次在哪里出现？",
                "intentHint", "SELECTION_QA",
                "scope", Map.of(
                        "level", "SELECTION",
                        "bookId", bookId,
                        "spineIndex", 2,
                        "spoilerGuard", true,
                        "pageAnchorExcerpt", "我在阳台上看见萨拉玛诺走过街道",
                        "selection", Map.of(
                                "quote", "萨拉玛诺",
                                "beforeContext", "今天天气晴朗，我在阳台上看见",
                                "afterContext", "走过街道。")));

        String sseBody = performSse(token, payload);
        assertThat(sseBody).contains("event:meta");
        assertThat(sseBody).contains("event:step");
        assertThat(sseBody).contains("event:context");
        assertThat(sseBody).contains("event:token");
        assertThat(sseBody).contains("event:done");
        assertThat(sseBody).contains("[C1]");
        assertThat(sseBody).doesNotContain("[C99]");
        assertThat(sseBody).doesNotContain("彻底失踪");

        // Verify V27 scope columns persisted cleanly on USER message
        Map<String, Object> msgRow = jdbc.queryForMap("""
                SELECT session_id, scope_level, spoiler_guard, selection_quote
                FROM chat_messages
                WHERE user_id = ? AND request_id = ? AND role = 'USER'
                """, userId, requestId);
        assertThat(msgRow.get("scope_level")).isEqualTo("SELECTION");
        assertThat(msgRow.get("spoiler_guard")).isEqualTo(true);
        assertThat(msgRow.get("selection_quote")).isEqualTo("萨拉玛诺");

        // Verify citation persisted pointing to chunk 0 (firstChunk)
        Long citedChunkId = jdbc.queryForObject("""
                SELECT c.chunk_id
                FROM chat_message_citations c
                JOIN chat_messages m ON m.id = c.message_id
                WHERE m.user_id = ? AND m.request_id = ? AND m.role = 'ASSISTANT'
                """, Long.class, userId, requestId);
        assertThat(citedChunkId).isEqualTo(firstChunk);

        // Idempotent replay with same requestId does NOT invoke ChatModel again
        String replayBody = performSse(token, payload);
        assertThat(replayBody).contains("event:done", "[C1]", "萨拉玛诺老头住在同层");
        var retry = new HashMap<>(payload);
        retry.put("sessionId", msgRow.get("session_id"));
        assertThat(performSse(token, retry)).contains("event:done");
        retry.put("scope", Map.of("level", "WHOLE_BOOK", "bookId", bookId));
        assertThat(performSse(token, retry)).contains("event:error", "409").doesNotContain("event:done");
        verify(chatModel, times(2)).call(any(Prompt.class));
        verify(chatModel, times(1)).stream(any(Prompt.class));
    }

    private String performSse(String token, Map<String, Object> payload) throws Exception {
        MvcResult started = mvc.perform(post("/api/agent/stream")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(json.writeValueAsString(payload)))
                .andExpect(request().asyncStarted())
                .andReturn();
        started.getAsyncResult(15000);
        return mvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private Long seedBook(Long user, String title) {
        return new AgentCorpus(jdbc, json).seedBook(user, title);
    }

    private Long seedChunk(Long user, Long book, int index, int spine, String title, String role, String text)
            throws Exception {
        return new AgentCorpus(jdbc, json).seedChunk(user, book, index, spine, title, role, text);
    }
}
