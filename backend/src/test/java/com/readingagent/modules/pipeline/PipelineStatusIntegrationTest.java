package com.readingagent.modules.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class PipelineStatusIntegrationTest {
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

    @Test
    void returnsParseStatusOnlyToOwningUser() throws Exception {
        AuthenticatedUser userA = registerAndLogin("pipe_a_" + shortId());
        AuthenticatedUser userB = registerAndLogin("pipe_b_" + shortId());
        Long bookId = seedBook(userA.id(), "Pipeline status book");
        jdbc.update("""
                INSERT INTO parse_jobs (user_id, book_id, status, total_chunks, attempt_count)
                VALUES (?, ?, 'PENDING', 0, 0)
                """, userA.id(), bookId);

        mvc.perform(get("/api/books/{bookId}/parse-status", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bookId").value(bookId))
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.totalChunks").value(0));

        mvc.perform(get("/api/books/{bookId}/parse-status", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/books/{bookId}/parse-status", bookId))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void returnsNotFoundWhenOwnedBookHasNoParseJob() throws Exception {
        AuthenticatedUser user = registerAndLogin("pipe_q_" + shortId());
        Long bookId = seedBook(user.id(), "No job book");

        mvc.perform(get("/api/books/{bookId}/parse-status", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Parse job not found"));
    }

    @Test
    void retriesFailedJobOnlyForOwnerAndOnlyOnce() throws Exception {
        AuthenticatedUser userA = registerAndLogin("pipe_r_a_" + shortId());
        AuthenticatedUser userB = registerAndLogin("pipe_r_b_" + shortId());
        Long bookId = seedBook(userA.id(), "Retry book");
        jdbc.update("""
                INSERT INTO parse_jobs (
                    user_id, book_id, status, total_chunks, error_message, attempt_count
                ) VALUES (?, ?, 'FAILED', 4, 'parser failed', 2)
                """, userA.id(), bookId);

        mvc.perform(post("/api/books/{bookId}/parse-retry", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token()))
                .andExpect(status().isNotFound());

        mvc.perform(post("/api/books/{bookId}/parse-retry", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.totalChunks").value(0))
                .andExpect(jsonPath("$.data.attemptCount").value(2));

        assertThat(jdbc.queryForObject(
                "SELECT error_message FROM parse_jobs WHERE book_id = ?",
                String.class, bookId)).isNull();

        mvc.perform(post("/api/books/{bookId}/parse-retry", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.message").value("Only failed parse jobs can be retried"));
    }

    private Long seedBook(Long userId, String title) throws Exception {
        return jdbc.queryForObject("""
                INSERT INTO books (
                    user_id, title, original_filename, object_key, file_hash,
                    file_size, content_type, reading_status
                ) VALUES (?, ?, ?, ?, ?, 1024, 'application/epub+zip', 'UNREAD')
                RETURNING id
                """,
                Long.class, userId, title, title + ".epub",
                "books/" + userId + "/" + UUID.randomUUID() + ".epub",
                sha256(userId + ":" + title));
    }

    private AuthenticatedUser registerAndLogin(String username) throws Exception {
        String body = json.writeValueAsString(Map.of(
                "username", username,
                "password", "password123"));
        mvc.perform(post("/api/auth/register").contentType("application/json").content(body))
                .andExpect(status().isOk());
        var response = mvc.perform(post("/api/auth/login")
                        .contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andReturn();
        var data = json.readTree(response.getResponse().getContentAsByteArray()).path("data");
        return new AuthenticatedUser(data.path("userId").asLong(), data.path("token").asText());
    }

    private String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private record AuthenticatedUser(Long id, String token) {
    }
}
