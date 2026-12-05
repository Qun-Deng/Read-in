package com.readingagent.modules.reading;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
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
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class ReadingProgressIntegrationTest {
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
    void upsertsLatestProgressLinksStatusAndRejectsStaleOrForeignUpdates() throws Exception {
        AuthenticatedUser userA = registerAndLogin("prog_a_" + shortId());
        AuthenticatedUser userB = registerAndLogin("prog_b_" + shortId());
        Long bookId = seedBook(userA.id(), "Progress book");

        mvc.perform(get("/api/books/{bookId}/progress", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(nullValue()));

        OffsetDateTime initial = OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(3);
        mvc.perform(put("/api/books/{bookId}/progress", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(progressBody("epubcfi(/6/14!/4/2/1:0)", 35.0, initial)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.progressPercent").value(35.0));
        assertThat(bookStatus(bookId)).isEqualTo("READING");

        OffsetDateTime latest = initial.plusMinutes(1);
        mvc.perform(put("/api/books/{bookId}/progress", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(progressBody("epubcfi(/6/14!/4/2/1:8)", 100.0, latest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.progressPercent").value(100.0));
        assertThat(bookStatus(bookId)).isEqualTo("FINISHED");

        mvc.perform(put("/api/books/{bookId}/progress", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(progressBody("epubcfi(/6/14!/4/2/1:0)", 10.0, initial.minusMinutes(1))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.progressPercent").value(100.0))
                .andExpect(jsonPath("$.data.cfi").value("epubcfi(/6/14!/4/2/1:8)"));
        assertThat(bookStatus(bookId)).isEqualTo("FINISHED");

        mvc.perform(put("/api/books/{bookId}/progress", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(progressBody("epubcfi(/6/2)", 20.0, latest.plusMinutes(1))))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/books/{bookId}/progress", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token()))
                .andExpect(status().isNotFound());

        mvc.perform(put("/api/books/{bookId}/progress", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(progressBody("epubcfi(/6/2)", 101.0, latest.plusMinutes(1))))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/api/books/{bookId}/progress", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(progressBody("epubcfi(/6/2)", 20.0,
                                OffsetDateTime.now(ZoneOffset.UTC).plusHours(1))))
                .andExpect(status().isBadRequest());
    }

    private String progressBody(String cfi, double percent, OffsetDateTime timestamp) throws Exception {
        return json.writeValueAsString(Map.of(
                "cfi", cfi,
                "progressPercent", percent,
                "clientUpdatedAt", timestamp.toString()));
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

    private String bookStatus(Long bookId) {
        return jdbc.queryForObject("SELECT reading_status FROM books WHERE id = ?", String.class, bookId);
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
