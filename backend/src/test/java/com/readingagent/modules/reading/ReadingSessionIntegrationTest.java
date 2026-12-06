package com.readingagent.modules.reading;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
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
                        .content(sessionBody(clientSessionId, startedAt, 300, 480)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bookId").value(bookId))
                .andExpect(jsonPath("$.data.durationSeconds").value(300))
                .andExpect(jsonPath("$.data.readDate").value(startedAt.toLocalDate().toString()))
                .andReturn();
        long sessionId = json.readTree(first.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();
        LocalDateTime localStartedAt = jdbc.queryForObject("""
                SELECT local_started_at FROM reading_sessions WHERE id = ?
                """, LocalDateTime.class, sessionId);
        assertThat(Math.abs(Duration.between(
                localStartedAt, startedAt.toLocalDateTime()).toNanos()))
                .isLessThanOrEqualTo(1_000);

        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(clientSessionId, startedAt, 300, 480)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(sessionId));
        assertThat(sessionCount(userA.id())).isEqualTo(1);

        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(clientSessionId, startedAt, 301, 480)))
                .andExpect(status().isConflict());
        assertThat(sessionCount(userA.id())).isEqualTo(1);
        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(clientSessionId, startedAt, 300, 0)))
                .andExpect(status().isConflict());
        assertThat(sessionCount(userA.id())).isEqualTo(1);

        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(UUID.randomUUID(), startedAt, 0, 480)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(UUID.randomUUID(), startedAt, 7201, 480)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(UUID.randomUUID(), startedAt, 120, -841)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(UUID.randomUUID(), startedAt, 120, 841)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(UUID.randomUUID(),
                                OffsetDateTime.now(ZoneOffset.UTC).plusHours(1), 120, 0)))
                .andExpect(status().isBadRequest());
        OffsetDateTime dayBoundary = OffsetDateTime.now(ZoneOffset.UTC)
                .minusDays(1).withHour(0).withMinute(1);
        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(UUID.randomUUID(), dayBoundary, 120, -720)))
                .andExpect(status().isBadRequest());
        assertThat(sessionCount(userA.id())).isEqualTo(1);

        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(UUID.randomUUID(), startedAt, 120, 480)))
                .andExpect(status().isNotFound());
    }

    @Test
    void keepsLegacySessionsUnknownWithoutGuessingTheClientOffset() throws Exception {
        AuthenticatedUser user = registerAndLogin("ses_legacy_" + shortId());
        Long bookId = seedBook(user.id(), "Legacy session book");
        UUID clientSessionId = UUID.randomUUID();
        OffsetDateTime startedAt = OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(5);
        String body = sessionBody(clientSessionId, startedAt, 120, null);

        var response = mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        long sessionId = json.readTree(response.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();

        assertThat(jdbc.queryForObject("""
                SELECT local_started_at FROM reading_sessions WHERE id = ?
                """, LocalDateTime.class, sessionId)).isNull();

        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(sessionId));
        assertThat(sessionCount(user.id())).isEqualTo(1);
    }

    private String sessionBody(
            UUID clientSessionId,
            OffsetDateTime startedAt,
            int durationSeconds,
            Integer timezoneOffsetMinutes) throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("clientSessionId", clientSessionId.toString());
        body.put("startedAt", startedAt.toString());
        body.put("readDate", startedAt.toLocalDate().toString());
        body.put("durationSeconds", durationSeconds);
        if (timezoneOffsetMinutes != null) {
            body.put("timezoneOffsetMinutes", timezoneOffsetMinutes);
        }
        return json.writeValueAsString(body);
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
