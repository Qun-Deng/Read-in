package com.readingagent.modules.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.chat.generation.AnswerGenerator;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.context.ContextCitation;
import com.readingagent.modules.rag.context.ContextPacket;
import com.readingagent.modules.rag.context.ContextSnapshot;
import com.readingagent.modules.rag.context.RagContextBuilder;
import io.jsonwebtoken.Jwts;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class GroundedChatControllerIntegrationTest {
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
    @MockitoBean RagContextBuilder contextBuilder;
    @MockitoBean AnswerGenerator answerGenerator;

    @Test
    void streamsAStoredGroundedAnswerAndReusesTheCompletedTurn() throws Exception {
        AuthenticatedUser user = registerAndLogin("chat_api_" + shortId());
        Long bookId = seedBook(user.id());
        Long chunkId = seedChunk(user.id(), bookId, "Supported passage");
        ContextCitation citation = new ContextCitation("C1", chunkId, bookId,
                "Supported passage", new SourceAnchor("Chapter", 1, 0, "Supported passage"));
        ContextPacket context = new ContextPacket("system", "user", List.of(citation),
                new ContextSnapshot("book_qa", 1, bookId, 10, 100,
                        List.of(chunkId), List.of(), null));
        when(contextBuilder.build(bookId, "question", 10, null)).thenReturn(context);
        when(answerGenerator.generate(context)).thenReturn("Answer [C1] forged [C9]");
        UUID requestId = UUID.randomUUID();
        String body = json.writeValueAsString(Map.of(
                "requestId", requestId,
                "question", "question",
                "maxChunkIndex", 10));

        var first = mvc.perform(post("/api/books/{bookId}/chat", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.answer").value("Answer [C1] forged"))
                .andExpect(jsonPath("$.data.citations[0].label").value("C1"))
                .andExpect(jsonPath("$.data.citations[0].chunkId").value(chunkId))
                .andExpect(jsonPath("$.data.citations[0].bookId").value(bookId))
                .andReturn();
        long sessionId = json.readTree(first.getResponse().getContentAsByteArray())
                .path("data").path("sessionId").asLong();

        mvc.perform(get("/api/books/{bookId}/chat/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(sessionId))
                .andExpect(jsonPath("$.data[0].preview").value("question"))
                .andExpect(jsonPath("$.data[0].questionCount").value(1));
        mvc.perform(get("/api/books/{bookId}/chat/sessions/{sessionId}", bookId, sessionId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.messages.length()").value(2))
                .andExpect(jsonPath("$.data.messages[1].citations[0].label").value("C1"))
                .andExpect(jsonPath("$.data.messages[1].citations[0].spineIndex").value(1));

        mvc.perform(post("/api/books/{bookId}/chat", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sessionId").value(sessionId))
                .andExpect(jsonPath("$.data.answer").value("Answer [C1] forged"));
        verify(answerGenerator).generate(context);
        assertThat(messageCount(user.id(), requestId)).isEqualTo(2);
        assertThat(citationCount(user.id())).isEqualTo(1);
    }

    @Test
    void returnsADeterministicAnswerForAnEmptyIndexWithoutCallingTheModel() throws Exception {
        AuthenticatedUser user = registerAndLogin("chat_empty_" + shortId());
        Long bookId = seedBook(user.id());
        when(contextBuilder.build(bookId, "question", null, null))
                .thenReturn(new ContextPacket("system", "user", List.of(),
                        new ContextSnapshot("book_qa", 1, bookId, null, 50,
                                List.of(), List.of(), null)));

        mvc.perform(post("/api/books/{bookId}/chat", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "requestId", UUID.randomUUID(),
                                "question", "question"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.answer")
                        .value("\u5f53\u524d\u4e66\u7c4d\u4e2d\u6ca1\u6709\u627e\u5230\u53ef\u5f15\u7528\u7684\u5185\u5bb9\u3002"))
                .andExpect(jsonPath("$.data.citations").isEmpty());
        verify(answerGenerator, never()).generate(any());
    }

    @Test
    void rejectsForeignBooksBeforeGeneration() throws Exception {
        AuthenticatedUser owner = registerAndLogin("chat_owner_" + shortId());
        AuthenticatedUser other = registerAndLogin("chat_other_" + shortId());
        Long bookId = seedBook(owner.id());

        mvc.perform(post("/api/books/{bookId}/chat", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + other.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "requestId", UUID.randomUUID(),
                                "question", "question"))))
                .andExpect(status().isNotFound());
        verify(answerGenerator, never()).generate(any());
    }

    @Test
    void deletesOwnedBookChatSessionsAndCascadesTheirMessages() throws Exception {
        AuthenticatedUser owner = registerAndLogin("cdel_o_" + shortId());
        AuthenticatedUser other = registerAndLogin("cdel_x_" + shortId());
        Long bookId = seedBook(owner.id());
        Long sessionId = jdbc.queryForObject("""
                INSERT INTO chat_sessions (user_id, book_id) VALUES (?, ?) RETURNING id
                """, Long.class, owner.id(), bookId);
        jdbc.update("""
                INSERT INTO chat_messages (session_id, user_id, request_id, role, content, status)
                VALUES (?, ?, ?, 'USER', 'question', 'COMPLETED')
                """, sessionId, owner.id(), UUID.randomUUID());

        mvc.perform(delete("/api/books/{bookId}/chat/sessions/{sessionId}", bookId, sessionId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + other.token()))
                .andExpect(status().isNotFound());

        mvc.perform(delete("/api/books/{bookId}/chat/sessions/{sessionId}", bookId, sessionId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + owner.token()))
                .andExpect(status().isOk());

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM chat_sessions WHERE id = ?", Long.class, sessionId)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM chat_messages WHERE session_id = ?", Long.class, sessionId)).isZero();
    }

    private Long seedBook(Long userId) {
        String key = UUID.randomUUID().toString().replace("-", "");
        return jdbc.queryForObject("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size)
                VALUES (?, 'Chat book', 'book.epub', ?, ?, 1024) RETURNING id
                """, Long.class, userId, "books/" + userId + "/" + key, key + key);
    }

    private Long seedChunk(Long userId, Long bookId, String content) throws Exception {
        SourceAnchor anchor = new SourceAnchor("Chapter", 1, 0, content);
        String vector = "[" + String.join(",", Collections.nCopies(1536, "0")) + "]";
        return jdbc.queryForObject("""
                INSERT INTO book_chunks (
                    user_id, book_id, chunk_index, chapter_title, anchor_json,
                    content, embedding, embedding_model
                ) VALUES (?, ?, 0, 'Chapter', CAST(? AS jsonb), ?, CAST(? AS vector), 'test-model')
                RETURNING id
                """, Long.class, userId, bookId, json.writeValueAsString(anchor), content, vector);
    }

    private long messageCount(Long userId, UUID requestId) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM chat_messages WHERE user_id = ? AND request_id = ?
                """, Long.class, userId, requestId);
    }

    private long citationCount(Long userId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM chat_message_citations WHERE user_id = ?",
                Long.class, userId);
    }

    private AuthenticatedUser registerAndLogin(String username) throws Exception {
        String body = json.writeValueAsString(Map.of(
                "username", username,
                "password", "password123"));
        mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        var response = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn();
        var data = json.readTree(response.getResponse().getContentAsByteArray()).path("data");
        return new AuthenticatedUser(data.path("userId").asLong(), data.path("token").asText());
    }

    private String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private record AuthenticatedUser(Long id, String token) {
    }
}
