package com.readingagent.modules.reading;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class ReadingStatsIntegrationTest {
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();
    private static final ZoneId USER_ZONE = ZoneId.of("Asia/Shanghai");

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
    void aggregatesOnlyCurrentUsersSessionsAndBuildsAscendingHeatmap() throws Exception {
        AuthenticatedUser userA = registerAndLogin("stats_a_" + shortId());
        AuthenticatedUser userB = registerAndLogin("stats_b_" + shortId());
        Long bookA = seedBook(userA.id(), "Stats book A");
        Long bookB = seedBook(userB.id(), "Stats book B");

        LocalDate today = LocalDate.now(USER_ZONE);
        OffsetDateTime todayStart = today.atTime(0, 1).atZone(USER_ZONE).toOffsetDateTime();
        OffsetDateTime yesterdayStart = today.minusDays(1).atTime(0, 1)
                .atZone(USER_ZONE).toOffsetDateTime();

        reportSession(userA.token(), bookA, todayStart, 120);
        reportSession(userA.token(), bookA, todayStart.plusMinutes(5), 180);
        reportSession(userA.token(), bookA, yesterdayStart, 60);
        reportSession(userB.token(), bookB, todayStart, 500);

        mvc.perform(get("/api/reading/stats/summary")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalSeconds").value(360))
                .andExpect(jsonPath("$.data.todaySeconds").value(300))
                .andExpect(jsonPath("$.data.totalSessions").value(3))
                .andExpect(jsonPath("$.data.finishedBooks").value(0));

        var heatmap = mvc.perform(get("/api/reading/stats/heatmap")
                        .param("days", "2")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].date").value(today.minusDays(1).toString()))
                .andExpect(jsonPath("$.data[0].totalSeconds").value(60))
                .andExpect(jsonPath("$.data[1].date").value(today.toString()))
                .andExpect(jsonPath("$.data[1].totalSeconds").value(300))
                .andReturn();
        assertThat(heatmap.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("500");

        mvc.perform(get("/api/reading/stats/heatmap").param("days", "0")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/reading/stats/heatmap").param("days", "366")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/reading/stats/summary"))
                .andExpect(status().isUnauthorized());
    }

    private void reportSession(String token, Long bookId, OffsetDateTime startedAt, int duration)
            throws Exception {
        String body = json.writeValueAsString(Map.of(
                "clientSessionId", UUID.randomUUID().toString(),
                "startedAt", startedAt.toString(),
                "readDate", startedAt.toLocalDate().toString(),
                "durationSeconds", duration));
        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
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
