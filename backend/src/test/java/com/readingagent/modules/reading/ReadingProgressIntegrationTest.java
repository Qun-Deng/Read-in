package com.readingagent.modules.reading;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.reading.mapper.ReadingProgressMapper;
import io.jsonwebtoken.Jwts;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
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
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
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
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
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
    @Autowired ReadingProgressMapper progress;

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
                .andExpect(jsonPath("$.data.progressPercent").value(35.0))
                .andExpect(jsonPath("$.data.spineIndex").value(nullValue()));
        assertThat(bookStatus(bookId)).isEqualTo("READING");

        OffsetDateTime latest = initial.plusMinutes(1);
        mvc.perform(put("/api/books/{bookId}/progress", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(progressBody("epubcfi(/6/14!/4/2/1:8)", 100.0, 7, latest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.progressPercent").value(100.0))
                .andExpect(jsonPath("$.data.spineIndex").value(7));
        assertThat(bookStatus(bookId)).isEqualTo("FINISHED");

        mvc.perform(put("/api/books/{bookId}/progress", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(progressBody("epubcfi(/6/14!/4/2/1:8)", 100.0, 7, latest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.progressPercent").value(100.0))
                .andExpect(jsonPath("$.data.spineIndex").value(7));

        mvc.perform(put("/api/books/{bookId}/progress", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(progressBody("epubcfi(/6/2!/4/2/1:0)", 10.0, 1, initial.minusMinutes(1))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.progressPercent").value(100.0))
                .andExpect(jsonPath("$.data.cfi").value("epubcfi(/6/14!/4/2/1:8)"))
                .andExpect(jsonPath("$.data.spineIndex").value(7));
        assertThat(bookStatus(bookId)).isEqualTo("FINISHED");

        mvc.perform(put("/api/books/{bookId}/progress", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(progressBody("epubcfi(/6/14!/4/2/1:8)", 90.0,
                                latest.plusMinutes(1))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.progressPercent").value(90.0))
                .andExpect(jsonPath("$.data.spineIndex").value(7));

        mvc.perform(put("/api/books/{bookId}/progress", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(progressBody("epubcfi(/6/2)", 20.0, 1, latest.plusMinutes(2))))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/books/{bookId}/progress", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/books/{bookId}/progress", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.spineIndex").value(7))
                .andExpect(jsonPath("$.data.progressPercent").value(90.0));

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
        mvc.perform(put("/api/books/{bookId}/progress", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(progressBody("epubcfi(/6/2)", 20.0, 0, latest.plusMinutes(2))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void replaySkipsUpdateAndLegacyRelocationDoesNotReuseAnUnrelatedSpine() throws Exception {
        Long userId = registerAndLogin("replay_" + shortId()).id();
        Long bookId = seedBook(userId, "Replay book");
        var timestamp = OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1);
        var percent = new BigDecimal("10.00");
        String cfi = "epubcfi(/6/2)";

        assertThat(progress.upsert(userId, bookId, cfi, percent, 1, timestamp)).isNotNull();
        // An unchanged row is excluded from PostgreSQL RETURNING, just like a stale write.
        assertThat(progress.upsert(userId, bookId, cfi, percent, 1, timestamp)).isNull();
        assertThat(progress.selectOwned(userId, bookId).getSpineIndex()).isEqualTo(1);

        progress.upsert(userId, bookId, "epubcfi(/6/8)", percent, null, timestamp.plusSeconds(1));
        assertThat(progress.selectOwned(userId, bookId).getSpineIndex()).isNull();
    }

    private String progressBody(String cfi, double percent, OffsetDateTime timestamp) throws Exception {
        return progressBody(cfi, percent, null, timestamp);
    }

    private String progressBody(
            String cfi, double percent, Integer spineIndex, OffsetDateTime timestamp) throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("cfi", cfi);
        body.put("progressPercent", percent);
        if (spineIndex != null) {
            body.put("spineIndex", spineIndex);
        }
        body.put("clientUpdatedAt", timestamp.toString());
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
