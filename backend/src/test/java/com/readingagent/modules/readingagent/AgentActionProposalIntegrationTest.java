package com.readingagent.modules.readingagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.readingagent.engine.ReadingAgentEngine;
import com.readingagent.modules.readingagent.model.AgentActionProposal;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ReadingScope;
import com.readingagent.modules.readingagent.service.AgentConversationStore;
import io.jsonwebtoken.Jwts;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests for {@code POST /api/agent/proposals/confirm} verifying Human-in-the-Loop
 * persistence for {@code SAVE_ANNOTATION}, {@code DRAFT_REFLECTION}, and {@code GRAPH_LINK}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class AgentActionProposalIntegrationTest {
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired AgentConversationStore conversations;
    @Autowired ReadingAgentEngine engine;
    @MockitoBean EmbeddingClient embeddingClient;

    @Test
    void replayIncludesReceiptAtOriginalIndexWithoutRewritingCards() throws Exception {
        var reader = registerAndLogin("card_" + UUID.randomUUID().toString().substring(0, 8));
        var request = new ReadingAgentRequest(null, UUID.randomUUID(), "札记", null, ReadingScope.library());
        var scope = engine.resolveScope(reader.userId(), request, ZoneId.of("UTC"));
        var turn = conversations.startTurn(scope, request);
        var book = insertBook(reader.userId(), "夜间图书馆");
        var payload = Map.<String, Object>of("bookId", book, "content", "原稿");
        var card = AgentActionProposal.of("DRAFT_REFLECTION", null, "札记", payload);
        conversations.complete(reader.userId(), turn, "请确认", List.of(), List.of(card, card));
        var receipt = confirm(reader, Map.of("requestId", request.requestId(), "actionIndex", 1,
                "type", card.type(), "payload", payload, "editedContent", "定稿"), 200);
        var started = mvc.perform(post("/api/agent/stream").param("tz", "UTC")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reader.token())
                        .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                        .content(json.writeValueAsString(request)))
                .andReturn();
        started.getAsyncResult(10000);
        String events = mvc.perform(asyncDispatch(started)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(events).contains("event:done").doesNotContain("event:error", "event:token");
        var done = json.readTree(events.substring(events.lastIndexOf("data:") + 5));
        assertThat(done.required("requestId").asText()).isEqualTo(request.requestId().toString());
        assertThat(done.required("actions").get(1).at("/payload/content").asText()).isEqualTo("原稿");
        assertThat(done.at("/actionReceipts/1")).isEqualTo(receipt);
        assertThat(done.at("/actionReceipts/0").isMissingNode()).isTrue();
    }

    @Test
    void confirmingTheSameCardConcurrentlyReturnsOneReceiptAndCannotChangeItsPayload() throws Exception {
        AuthUser reader = registerAndLogin("card_" + UUID.randomUUID().toString().substring(0, 8));
        long book = insertBook(reader.userId(), "夜间图书馆");
        long session = jdbc.queryForObject("""
                INSERT INTO chat_sessions (user_id, book_id, scope) VALUES (?, ?, 'BOOK') RETURNING id
                """, Long.class, reader.userId(), book);
        var requestId = UUID.randomUUID();
        var payload = Map.of("bookId", book, "content", "整理成一条札记");
        String card = json.writeValueAsString(Map.of("type", "DRAFT_REFLECTION", "payload", payload));
        jdbc.update("""
                INSERT INTO chat_messages (user_id,session_id,request_id,role,status,content,actions)
                VALUES (?,?,?,'ASSISTANT','COMPLETED','请确认',CAST(? AS jsonb))
                """, reader.userId(), session, requestId, "[" + card + "]");
        var body = json.writeValueAsString(Map.of("requestId", requestId, "actionIndex", 0,
                "type", "DRAFT_REFLECTION", "payload", payload));
        var barrier = new CyclicBarrier(2);
        Callable<Long> confirm = () -> {
            barrier.await(5, TimeUnit.SECONDS);
            var response = mvc.perform(post("/api/agent/proposals/confirm")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + reader.token())
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk()).andReturn().getResponse();
            return json.readTree(response.getContentAsByteArray()).required("data").required("resourceId").asLong();
        };
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = executor.submit(confirm);
            var two = executor.submit(confirm);
            assertThat(one.get()).isPositive().isEqualTo(two.get());
        }
        mvc.perform(post("/api/agent/proposals/confirm")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reader.token())
                        .contentType(MediaType.APPLICATION_JSON).content(body.replace("整理成一条札记", "换一条")))
                .andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM reading_reflections WHERE user_id=?",
                Integer.class, reader.userId())).isOne();
    }

    @Test
    void requiresTheOriginalCompletedCardAndValidatesEditsBeforeWriting() throws Exception {
        var reader = registerAndLogin("card_" + UUID.randomUUID().toString().substring(0, 8));
        var other = registerAndLogin("card_" + UUID.randomUUID().toString().substring(0, 8));
        long book = insertBook(reader.userId(), "夜航西飞");
        var card = Map.of("type", "DRAFT_REFLECTION", "payload", Map.of("bookId", book, "content", "原稿"));
        var body = proposal(reader, book, card);
        var requestId = body.get("requestId");
        for (String missing : List.of("requestId", "actionIndex", "both")) {
            var invalid = new HashMap<>(body);
            if (!"actionIndex".equals(missing)) invalid.remove("requestId");
            if (!"requestId".equals(missing)) invalid.remove("actionIndex");
            confirm(reader, invalid, 400);
        }
        confirm(other, body, 409);
        body.put("actionIndex", -1);
        confirm(reader, body, 400);
        body.put("actionIndex", 1);
        confirm(reader, body, 409);
        body.put("actionIndex", 0);
        body.put("type", "SAVE_ANNOTATION");
        confirm(reader, body, 409);
        body.put("editedContent", "试图改写批注");
        confirm(reader, body, 400);
        body.put("type", "DRAFT_REFLECTION");
        body.put("editedContent", "  ");
        confirm(reader, body, 400);
        body.put("editedContent", "改过的正文");
        for (var state : List.of("PENDING", "FAILED")) {
            jdbc.update("UPDATE chat_messages SET status=?, content=NULL WHERE request_id=?", state, requestId);
            confirm(reader, body, 409);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM reading_reflections WHERE user_id=?",
                Integer.class, reader.userId())).isZero();
        jdbc.update("UPDATE chat_messages SET status='COMPLETED', content='请确认' WHERE request_id=?", requestId);
        var receipt = confirm(reader, body, 200);
        assertThat(confirm(reader, body, 200)).isEqualTo(receipt);
        assertThat(jdbc.queryForList("SELECT content FROM reading_reflections WHERE user_id=?",
                String.class, reader.userId())).containsExactly("改过的正文");
    }

    private JsonNode confirm(AuthUser user, Map<String, Object> body, int code) throws Exception {
        var result = mvc.perform(post("/api/agent/proposals/confirm")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token())
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)))
                .andExpect(status().is(code)).andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray()).path("data");
    }

    private Map<String, Object> proposal(AuthUser user, long book, Map<String, ?> card) throws Exception {
        var requestId = UUID.randomUUID();
        long session = jdbc.queryForObject("""
                INSERT INTO chat_sessions (user_id, book_id, scope) VALUES (?, ?, 'BOOK') RETURNING id
                """, Long.class, user.userId(), book);
        jdbc.update("""
                INSERT INTO chat_messages (user_id,session_id,request_id,role,status,content,actions)
                VALUES (?,?,?,'ASSISTANT','COMPLETED','请确认',CAST(? AS jsonb))
                """, user.userId(), session, requestId, json.writeValueAsString(List.of(card)));
        var body = new HashMap<String, Object>(card);
        body.put("requestId", requestId);
        body.put("actionIndex", 0);
        return body;
    }

    @Test
    void confirmsAnnotationReflectionAndGraphLinkProposalsWithOwnershipEnforcement() throws Exception {
        AuthUser reader = registerAndLogin("hitl_reader_" + UUID.randomUUID().toString().substring(0, 8));
        AuthUser stranger = registerAndLogin("hitl_other_" + UUID.randomUUID().toString().substring(0, 8));

        long bookA = insertBook(reader.userId(), "夜航西飞");
        long bookB = insertBook(reader.userId(), "风沙星辰");
        long existingNote = insertNote(reader.userId(), bookA, "epubcfi(/6/2!/4/2)", "独自飞越大西洋");
        long targetNote = insertNote(reader.userId(), bookB, "epubcfi(/6/4!/4/2)", "星辰指引航向");

        // 1. SAVE_ANNOTATION updating an existing highlight note.
        mvc.perform(post("/api/agent/proposals/confirm")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reader.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(proposal(reader, bookA, Map.of(
                                "type", "SAVE_ANNOTATION",
                                "payload", Map.of(
                                        "bookId", bookA,
                                        "noteId", existingNote,
                                        "content", "孤独感在这里转化为一种清醒的自由。"))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.resourceId").value(existingNote));

        String updatedContent = jdbc.queryForObject(
                "SELECT content FROM reading_notes WHERE id = ?", String.class, existingNote);
        assertThat(updatedContent).isEqualTo("孤独感在这里转化为一种清醒的自由。");

        // 2. SAVE_ANNOTATION creating a new note directly from a selection anchor.
        String createRes = mvc.perform(post("/api/agent/proposals/confirm")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reader.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(proposal(reader, bookA, Map.of(
                                "type", "SAVE_ANNOTATION",
                                "payload", Map.of(
                                        "bookId", bookA,
                                        "cfi", "epubcfi(/6/6!/4/2:0,/6/6!/4/2:8)",
                                        "quote", "丹尼斯在机库里",
                                        "content", "飞行教官与重要引路人"))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        long createdNoteId = json.readTree(createRes).path("data").path("resourceId").asLong();
        assertThat(createdNoteId).isPositive();

        // 3. DRAFT_REFLECTION creating a chapter reflection.
        String reflRes = mvc.perform(post("/api/agent/proposals/confirm")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reader.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(proposal(reader, bookA, Map.of(
                                "type", "DRAFT_REFLECTION",
                                "payload", Map.of(
                                        "bookId", bookA,
                                        "spineIndex", 2,
                                        "chapterTitle", "第二章",
                                        "content", "整章以飞行隐喻人生的不确定性。"))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        long reflectionId = json.readTree(reflRes).path("data").path("resourceId").asLong();
        assertThat(reflectionId).isPositive();

        // 4. GRAPH_LINK persisting a MANUAL link into knowledge_links.
        String linkRes = mvc.perform(post("/api/agent/proposals/confirm")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reader.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(proposal(reader, bookA, Map.of(
                                "type", "GRAPH_LINK",
                                "payload", Map.of(
                                        "sourceNoteId", existingNote,
                                        "targetNoteId", targetNote,
                                        "relationType", "COMPLEMENT",
                                        "explanation", "两段飞行手记共同呼应了孤独中的定向感。"))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();
        long linkId = json.readTree(linkRes).path("data").path("resourceId").asLong();
        assertThat(linkId).isPositive();

        String origin = jdbc.queryForObject(
                "SELECT origin FROM knowledge_links WHERE id = ?", String.class, linkId);
        assertThat(origin).isEqualTo("MANUAL");

        // 5. Cross-user ownership enforcement: stranger cannot mutate reader's note.
        mvc.perform(post("/api/agent/proposals/confirm")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + stranger.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(proposal(stranger, insertBook(stranger.userId(), "他人书籍"), Map.of(
                                "type", "GRAPH_LINK",
                                "payload", Map.of(
                                        "sourceNoteId", existingNote,
                                        "targetNoteId", targetNote,
                                        "relationType", "COMPLEMENT",
                                        "explanation", "unauthorized"))))))
                .andExpect(status().isNotFound());
    }

    private AuthUser registerAndLogin(String username) throws Exception {
        mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", "password123"))))
                .andExpect(status().isOk());
        String body = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", "password123"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode data = json.readTree(body).path("data");
        return new AuthUser(data.path("userId").asLong(), data.path("token").asText());
    }

    private long insertBook(long userId, String title) {
        String key = UUID.randomUUID().toString().replace("-", "");
        return jdbc.queryForObject("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size)
                VALUES (?, ?, ?, ?, ?, 1024)
                RETURNING id
                """, Long.class, userId, title, title + ".epub", "books/" + key + ".epub", key + key);
    }

    private long insertNote(long userId, long bookId, String cfi, String quote) {
        return jdbc.queryForObject("""
                INSERT INTO reading_notes (user_id, book_id, cfi, quote, color)
                VALUES (?, ?, ?, ?, 'YELLOW')
                RETURNING id
                """, Long.class, userId, bookId, cfi, quote);
    }

    private record AuthUser(long userId, String token) {
    }
}
