package com.readingagent.modules.home;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class HomeIntegrationTest {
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
    void summarisesTheReadersDesk() throws Exception {
        AuthenticatedUser reader = registerAndLogin("home_a_" + shortId());
        AuthenticatedUser stranger = registerAndLogin("home_b_" + shortId());
        long older = seedBook(reader.id(), "Older read");
        long recent = seedBook(reader.id(), "Recent read");
        long unopened = seedBook(reader.id(), "Unopened");
        long finished = seedBook(reader.id(), "Finished");
        jdbc.update("UPDATE books SET reading_status = 'FINISHED' WHERE id = ?", finished);
        progress(reader.id(), older, "20.00", "2 days");
        progress(reader.id(), recent, "64.50", "1 hour");
        progress(reader.id(), finished, "100.00", "1 minute");

        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        session(reader.id(), recent, today, 600);
        session(reader.id(), recent, today, 300);
        session(reader.id(), older, today.minusDays(1), 1200);
        session(reader.id(), older, today.minusDays(2), 60);
        session(reader.id(), older, today.minusDays(5), 900);
        session(reader.id(), older, today.minusDays(9), 900);

        for (int i = 1; i <= 4; i++) {
            jdbc.update("""
                    INSERT INTO reading_notes (user_id, book_id, cfi, quote, color, created_at)
                    VALUES (?, ?, 'epubcfi(/6/2)', ?, 'YELLOW', now() - make_interval(mins => ?))
                    """, reader.id(), recent, "划线 " + i, 10 - i);
        }
        jdbc.update("""
                INSERT INTO reading_reflections (user_id, book_id, spine_index, chapter_title, content)
                VALUES (?, ?, 3, '第三章', '最新的札记')
                """, reader.id(), recent);

        mvc.perform(get("/api/home").param("tz", "UTC").header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.continueReading[*].title", contains("Recent read", "Older read", "Unopened")))
                .andExpect(jsonPath("$.data.continueReading[0].progressPercent").value(64.5))
                .andExpect(jsonPath("$.data.continueReading[2].progressPercent").value(nullValue()))
                .andExpect(jsonPath("$.data.rhythm.todaySeconds").value(900))
                .andExpect(jsonPath("$.data.rhythm.weekSeconds").value(3060))
                .andExpect(jsonPath("$.data.rhythm.activeDaysThisWeek").value(4))
                .andExpect(jsonPath("$.data.rhythm.streakDays").value(3))
                .andExpect(jsonPath("$.data.counts.books").value(4))
                .andExpect(jsonPath("$.data.counts.notes").value(4))
                .andExpect(jsonPath("$.data.counts.reflections").value(1))
                .andExpect(jsonPath("$.data.recentNotes[*].quoteText", contains("划线 4", "划线 3", "划线 2")))
                .andExpect(jsonPath("$.data.latestReflection.content").value("最新的札记"))
                .andExpect(jsonPath("$.data.latestReflection.bookTitle").value("Recent read"))
                .andExpect(jsonPath("$.data.topConcepts", hasSize(0)))
                .andExpect(jsonPath("$.data.linksThisWeek").value(0));

        // Without today's reading, yesterday's run is still alive.
        jdbc.update("DELETE FROM reading_sessions WHERE user_id = ? AND read_date = ?", reader.id(), today);
        mvc.perform(get("/api/home").param("tz", "UTC").header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(jsonPath("$.data.rhythm.todaySeconds").value(0))
                .andExpect(jsonPath("$.data.rhythm.streakDays").value(2));

        mvc.perform(get("/api/home").header(HttpHeaders.AUTHORIZATION, bearer(stranger)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.continueReading", hasSize(0)))
                .andExpect(jsonPath("$.data.latestReflection").value(nullValue()))
                .andExpect(jsonPath("$.data.counts.books").value(0));
        mvc.perform(get("/api/home").param("tz", "Mars/Olympus").header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/home")).andExpect(status().isUnauthorized());
    }

    @Test
    void usesTheLastSessionEvenWithoutAPageTurnAndReturnsCurrentChapterOnly() throws Exception {
        var reader = registerAndLogin("desk_" + shortId());
        long book = seedBook(reader.id(), "Earlier page turn");
        progress(reader.id(), book, "30", "5 days");
        progress(reader.id(), seedBook(reader.id(), "Other book"), "60", "3 days");
        session(reader.id(), book, java.time.LocalDate.now(), 60);
        jdbc.update("UPDATE reading_progress SET spine_index = 2 WHERE book_id = ?", book);
        jdbc.update("""
                INSERT INTO parse_jobs (user_id, book_id, status, total_chunks, embedding_model, pipeline_version)
                VALUES (?, ?, 'READY', 2, 'home-test', 'test-v1')
                """, reader.id(), book);
        for (int spine : new int[]{1, 2}) {
            jdbc.update("""
                    INSERT INTO book_chunks (user_id, book_id, chunk_index, chapter_title, anchor_json, content, embedding, embedding_model)
                    VALUES (?, ?, ?, ?, jsonb_build_object('spineIndex', ?), 'test', array_fill(0::real, ARRAY[1536])::vector, 'home-test')
                    """, reader.id(), book, spine - 1, "Chapter " + spine, spine);
        }
        mvc.perform(get("/api/home").header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.continueReading[0].bookId").value(book))
                .andExpect(jsonPath("$.data.continueReading[0].chapterTitle").value("Chapter 2"))
                .andExpect(jsonPath("$.data.continueReading[0].parseStatus").value("READY"));
        jdbc.update("UPDATE books SET reading_status = 'FINISHED' WHERE user_id = ?", reader.id());
        mvc.perform(get("/api/home").header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(jsonPath("$.data.continueReading", hasSize(0)))
                .andExpect(jsonPath("$.data.lastFinished.title").isNotEmpty());
    }

    private void progress(long user, long book, String percent, String ago) {
        jdbc.update("""
                INSERT INTO reading_progress (user_id, book_id, cfi, progress_percent, client_updated_at, updated_at)
                VALUES (?, ?, 'epubcfi(/6/2)', CAST(? AS NUMERIC), now() - CAST(? AS INTERVAL), now() - CAST(? AS INTERVAL))
                """, user, book, percent, ago, ago);
    }

    private void session(long user, long book, java.time.LocalDate day, int seconds) {
        jdbc.update("""
                INSERT INTO reading_sessions (user_id, book_id, client_session_id, started_at, read_date, duration_seconds)
                VALUES (?, ?, ?, cast(? as date) + time '08:00', ?, ?)
                """, user, book, UUID.randomUUID(), day, day, seconds);
    }

    private static String bearer(AuthenticatedUser user) {
        return "Bearer " + user.token();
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
