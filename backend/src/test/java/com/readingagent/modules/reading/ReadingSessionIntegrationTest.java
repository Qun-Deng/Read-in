package com.readingagent.modules.reading;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class ReadingSessionIntegrationTest {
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
    void recordsIdempotentOwnedSessionsAndRejectsInvalidOrMismatchedReports() throws Exception {
        AuthenticatedUser userA = registerAndLogin("ses_a_" + shortId());
        AuthenticatedUser userB = registerAndLogin("ses_b_" + shortId());
        Long bookId = seedBook(userA.id(), "Session book");
        UUID clientSessionId = UUID.randomUUID();
        OffsetDateTime startedAt = OffsetDateTime.now(ZoneId.of("Asia/Shanghai")).minusMinutes(5);

        var first = mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(clientSessionId, startedAt, 300)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bookId").value(bookId))
                .andExpect(jsonPath("$.data.durationSeconds").value(300))
                .andExpect(jsonPath("$.data.readDate").value(startedAt.toLocalDate().toString()))
                .andReturn();
        long sessionId = json.readTree(first.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();

        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(clientSessionId, startedAt, 300)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(sessionId));
        assertThat(sessionCount(userA.id())).isEqualTo(1);

        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(clientSessionId, startedAt, 301)))
                .andExpect(status().isConflict());
        assertThat(sessionCount(userA.id())).isEqualTo(1);

        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(UUID.randomUUID(), startedAt, 0)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(UUID.randomUUID(), startedAt, 7201)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(UUID.randomUUID(),
                                OffsetDateTime.now(ZoneOffset.UTC).plusHours(1), 120)))
                .andExpect(status().isBadRequest());

        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(UUID.randomUUID(), startedAt, 120)))
                .andExpect(status().isNotFound());
    }

    private String sessionBody(UUID clientSessionId, OffsetDateTime startedAt, int durationSeconds)
            throws Exception {
        return json.writeValueAsString(Map.of(
                "clientSessionId", clientSessionId.toString(),
                "startedAt", startedAt.toString(),
                "readDate", startedAt.toLocalDate().toString(),
                "durationSeconds", durationSeconds));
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

    private long sessionCount(Long userId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM reading_sessions WHERE user_id = ?", Long.class, userId);
    }

    private AuthenticatedUser registerAndLogin(String username) throws Exception {
        String body = json.writeValueAsString(Map.of(
                "username", username,
                "password", "password123"));
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        var response = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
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
