package com.readingagent.modules.note;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class NoteManagementIntegrationTest {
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
    void updatesAndDeletesOnlyOwnedNotes() throws Exception {
        AuthenticatedUser userA = registerAndLogin("edit_a_" + shortId());
        AuthenticatedUser userB = registerAndLogin("edit_b_" + shortId());
        Long bookId = seedBook(userA.id(), "Manage notes book");
        Long noteId = createNote(userA.token(), bookId);

        mvc.perform(patch("/api/notes/{noteId}", noteId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "noteContent", "Updated content",
                                "color", "BLUE"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.noteContent").value("Updated content"))
                .andExpect(jsonPath("$.data.color").value("BLUE"));
        assertThat(jdbc.queryForObject(
                "SELECT content FROM reading_notes WHERE id = ?", String.class, noteId))
                .isEqualTo("Updated content");
        assertThat(noteColor(noteId)).isEqualTo("BLUE");

        mvc.perform(patch("/api/notes/{noteId}", noteId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("noteContent", "Hijacked", "color", "RED"))))
                .andExpect(status().isNotFound());
        assertThat(noteContent(noteId)).isEqualTo("Updated content");

        mvc.perform(patch("/api/notes/{noteId}", noteId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(patch("/api/notes/{noteId}", noteId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("color", "PINK"))))
                .andExpect(status().isBadRequest());

        mvc.perform(delete("/api/notes/{noteId}", noteId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token()))
                .andExpect(status().isNotFound());
        assertThat(noteCount(noteId)).isEqualTo(1);

        mvc.perform(delete("/api/notes/{noteId}", noteId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk());
        assertThat(noteCount(noteId)).isZero();
        mvc.perform(delete("/api/notes/{noteId}", noteId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/notes/{noteId}", noteId))
                .andExpect(status().isUnauthorized());
    }

    private Long createNote(String token, Long bookId) throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("cfiRange", "epubcfi(/6/14)");
        body.put("quoteText", "Original quote");
        body.put("chapterTitle", "Chapter One");
        body.put("noteContent", "Original content");
        body.put("color", "YELLOW");
        var response = mvc.perform(post("/api/books/{bookId}/notes", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return json.readTree(response.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();
    }

    private String noteContent(Long noteId) {
        return jdbc.queryForObject(
                "SELECT content FROM reading_notes WHERE id = ?", String.class, noteId);
    }

    private String noteColor(Long noteId) {
        return jdbc.queryForObject(
                "SELECT color FROM reading_notes WHERE id = ?", String.class, noteId);
    }

    private long noteCount(Long noteId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM reading_notes WHERE id = ?", Long.class, noteId);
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
