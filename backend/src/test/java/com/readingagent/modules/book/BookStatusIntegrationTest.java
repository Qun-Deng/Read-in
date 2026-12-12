package com.readingagent.modules.book;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class BookStatusIntegrationTest {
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
    void updatesOwnBookAndRejectsCrossUserChanges() throws Exception {
        AuthenticatedUser userA = registerAndLogin("status_a_" + shortId());
        AuthenticatedUser userB = registerAndLogin("status_b_" + shortId());
        Long bookA = seedBook(userA.id(), "Owner A book");
        Long bookB = seedBook(userB.id(), "Owner B book");

        mvc.perform(patch("/api/books/{id}/status", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "READING"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(bookA))
                .andExpect(jsonPath("$.data.status").value("READING"))
                .andExpect(jsonPath("$.data.objectKey").doesNotExist())
                .andExpect(jsonPath("$.data.fileHash").doesNotExist());

        assertThat(jdbc.queryForObject(
                "SELECT reading_status FROM books WHERE id = ?", String.class, bookA))
                .isEqualTo("READING");
        assertThat(jdbc.queryForObject(
                "SELECT updated_at FROM books WHERE id = ?", OffsetDateTime.class, bookA))
                .isAfter(OffsetDateTime.parse("2020-01-01T00:00:00Z"));

        mvc.perform(patch("/api/books/{id}/status", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "FINISHED"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
        assertThat(jdbc.queryForObject(
                "SELECT reading_status FROM books WHERE id = ?", String.class, bookA))
                .isEqualTo("READING");

        mvc.perform(patch("/api/books/{id}/status", bookB)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "FINISHED"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(bookB))
                .andExpect(jsonPath("$.data.status").value("FINISHED"));
    }

    @Test
    void rejectsInvalidStatusIdsAndMissingAuthentication() throws Exception {
        AuthenticatedUser user = registerAndLogin("status_q_" + shortId());
        Long bookId = seedBook(user.id(), "Validation book");

        mvc.perform(patch("/api/books/{id}/status", bookId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "READING"))))
                .andExpect(status().isUnauthorized());
        mvc.perform(patch("/api/books/{id}/status", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "BROKEN"))))
                .andExpect(status().isBadRequest());
        mvc.perform(patch("/api/books/{id}/status", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(patch("/api/books/{id}/status", 999999)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "READING"))))
                .andExpect(status().isNotFound());
        mvc.perform(patch("/api/books/not-a-number/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "READING"))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void renamesOwnBookAndRejectsCrossUserAndInvalidTitles() throws Exception {
        AuthenticatedUser userA = registerAndLogin("rename_a_" + shortId());
        AuthenticatedUser userB = registerAndLogin("rename_b_" + shortId());
        Long bookA = seedBook(userA.id(), "1(1)");

        mvc.perform(patch("/api/books/{id}", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "  三体 · 黑暗森林  "))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(bookA))
                .andExpect(jsonPath("$.data.title").value("三体 · 黑暗森林"));

        assertThat(jdbc.queryForObject(
                "SELECT title FROM books WHERE id = ?", String.class, bookA))
                .isEqualTo("三体 · 黑暗森林");

        mvc.perform(patch("/api/books/{id}", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "篡改书名"))))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject(
                "SELECT title FROM books WHERE id = ?", String.class, bookA))
                .isEqualTo("三体 · 黑暗森林");

        mvc.perform(patch("/api/books/{id}", bookA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "无权限"))))
                .andExpect(status().isUnauthorized());
        mvc.perform(patch("/api/books/{id}", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "   "))))
                .andExpect(status().isBadRequest());
        mvc.perform(patch("/api/books/{id}", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "书".repeat(256)))))
                .andExpect(status().isBadRequest());
    }

    private Long seedBook(Long userId, String title) throws Exception {
        OffsetDateTime oldTimestamp = OffsetDateTime.parse("2020-01-01T00:00:00Z");
        return jdbc.queryForObject("""
                INSERT INTO books (
                    user_id, title, original_filename, object_key, file_hash,
                    file_size, content_type, reading_status, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, 1024, 'application/epub+zip', 'UNREAD', ?, ?)
                RETURNING id
                """,
                Long.class,
                userId, title, title + ".epub",
                "books/" + userId + "/" + UUID.randomUUID() + ".epub",
                sha256(userId + ":" + title), oldTimestamp, oldTimestamp);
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
