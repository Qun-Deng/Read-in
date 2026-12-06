package com.readingagent.modules.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.chat.generation.StreamingAnswerGenerator;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.context.ContextCitation;
import com.readingagent.modules.rag.context.ContextPacket;
import com.readingagent.modules.rag.context.ContextSnapshot;
import com.readingagent.modules.rag.context.RagContextBuilder;
import io.jsonwebtoken.Jwts;
import java.nio.charset.StandardCharsets;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class ChatStreamControllerIntegrationTest {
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
    @MockitoBean StreamingAnswerGenerator answerGenerator;

    @Test
    void emitsMetaTokenAndDoneEvents() throws Exception {
        AuthenticatedUser user = registerAndLogin("chat_stream_" + shortId());
        Long bookId = seedBook(user.id());
        Long chunkId = seedChunk(user.id(), bookId, "Supported passage");
        ContextCitation citation = new ContextCitation("C1", chunkId, bookId,
                "Supported passage", new SourceAnchor("Chapter", 1, 0, "Supported passage"));
        ContextPacket context = new ContextPacket("system", "user", List.of(citation),
                new ContextSnapshot("book_qa", 1, bookId, 10, 100,
                        List.of(chunkId), List.of(), null));
        when(contextBuilder.build(bookId, "question", 10, null)).thenReturn(context);
        when(answerGenerator.stream(context)).thenReturn(Flux.just("Answer ", "[C1]"));

        var pending = mvc.perform(post("/api/books/{bookId}/chat/stream", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token())
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "requestId", UUID.randomUUID(),
                                "question", "question",
                                "maxChunkIndex", 10))))
                .andExpect(request().asyncStarted())
                .andReturn();
        pending.getAsyncResult(5000);

        String body = mvc.perform(asyncDispatch(pending))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(body).contains("event:meta", "event:token", "event:done", "Answer [C1]");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM chat_message_citations WHERE user_id = ?",
                Long.class, user.id())).isEqualTo(1);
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
