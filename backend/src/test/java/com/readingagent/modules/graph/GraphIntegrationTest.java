package com.readingagent.modules.graph;

import static org.hamcrest.Matchers.contains;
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
class GraphIntegrationTest {
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
        registry.add("graph.backfill.enabled", () -> "false");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    @Test
    void buildsOverviewAndSingleBookGraphsAndRemovesLinks() throws Exception {
        AuthenticatedUser reader = registerAndLogin("graph_a_" + shortId());
        AuthenticatedUser stranger = registerAndLogin("graph_b_" + shortId());
        long bookA = seedBook(reader.id(), "Graph book A");
        long bookB = seedBook(reader.id(), "Graph book B");
        long noteA1 = note(reader.id(), bookA, "自由意志是幻觉吗");
        long noteA2 = note(reader.id(), bookA, "选择塑造了人");
        long noteB1 = note(reader.id(), bookB, "意志与命运");
        long reflectionA = jdbc.queryForObject("""
                INSERT INTO reading_reflections (user_id, book_id, spine_index, chapter_title, content)
                VALUES (?, ?, 2, '第二章', '读完第二章，关于自由') RETURNING id
                """, Long.class, reader.id(), bookA);
        long chunkB = jdbc.queryForObject("""
                INSERT INTO book_chunks (user_id, book_id, chunk_index, chapter_title, anchor_json, content,
                                         embedding, embedding_model)
                VALUES (?, ?, 0, '命运', CAST(? AS jsonb), '命运并非注定', CAST(array_fill(0.1, ARRAY[1536]) AS vector), 'm')
                RETURNING id
                """, Long.class, reader.id(), bookB,
                "{\"chapterTitle\":\"命运\",\"spineIndex\":3,\"chunkIndex\":0,\"excerpt\":\"命运并非注定\"}");
        long freedom = concept(reader.id(), "自由");
        long will = concept(reader.id(), "意志");
        mention(reader.id(), source(reader.id(), bookA, "note_id", noteA1, true), freedom);
        mention(reader.id(), source(reader.id(), bookA, "note_id", noteA1, true), will);
        mention(reader.id(), source(reader.id(), bookA, "reflection_id", reflectionA, true), freedom);
        mention(reader.id(), source(reader.id(), bookB, "note_id", noteB1, true), will);
        source(reader.id(), bookA, "note_id", noteA2, false);
        long sameBookLink = link(reader.id(), noteA1, bookA, "NOTE", noteA2, bookA, "a");
        long crossBookLink = link(reader.id(), noteA1, bookA, "CHUNK", chunkB, bookB, "b");

        String pair = "/api/graph/links?first=" + bookB + "&second=" + bookA;
        mvc.perform(get(pair).header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(jsonPath("$.data[0].sourceNote.refId").value(noteA1))
                .andExpect(jsonPath("$.data[0].target.spineIndex").value(3));
        mvc.perform(get(pair).header(HttpHeaders.AUTHORIZATION, bearer(stranger)))
                .andExpect(jsonPath("$.data", hasSize(0)));

        mvc.perform(get("/api/graph").header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pendingSources").value(1))
                .andExpect(jsonPath("$.data.truncated").value(false))
                .andExpect(jsonPath("$.data.nodes[?(@.type == 'CONCEPT')].label", containsInAnyOrder("自由", "意志")))
                .andExpect(jsonPath("$.data.nodes[?(@.type == 'BOOK')].label",
                        containsInAnyOrder("Graph book A", "Graph book B")))
                .andExpect(jsonPath("$.data.edges[?(@.type == 'RELATES')].weight", contains(1)))
                .andExpect(jsonPath("$.data.edges[?(@.source == 'book:" + bookA + "' && @.target == 'concept:"
                        + freedom + "')].weight", contains(2)));

        mvc.perform(get("/api/graph").param("concepts", "1").header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(jsonPath("$.data.truncated").value(true))
                .andExpect(jsonPath("$.data.nodes[?(@.type == 'CONCEPT')].label", contains("意志")));

        mvc.perform(get("/api/graph").param("bookId", String.valueOf(bookA))
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nodes[?(@.type == 'NOTE')].refId",
                        containsInAnyOrder((int) noteA1, (int) noteA2)))
                .andExpect(jsonPath("$.data.nodes[?(@.type == 'REFLECTION')].spineIndex", contains(2)))
                .andExpect(jsonPath("$.data.nodes[?(@.type == 'PASSAGE')].bookTitle", contains("Graph book B")))
                .andExpect(jsonPath("$.data.nodes[?(@.type == 'PASSAGE')].chapterTitle", contains("命运")))
                .andExpect(jsonPath("$.data.edges[?(@.type == 'MENTIONS')]", hasSize(3)))
                .andExpect(jsonPath("$.data.edges[?(@.type == 'RELATES')].linkId",
                        containsInAnyOrder((int) sameBookLink, (int) crossBookLink)));

        mvc.perform(get("/api/notes/{id}/links", noteA2).header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(jsonPath("$.data[0].other.refId").value(noteA1))
                .andExpect(jsonPath("$.data[0].relationType").value("EXTENDS"));

        mvc.perform(delete("/api/graph/links/{id}", sameBookLink).header(HttpHeaders.AUTHORIZATION, bearer(stranger)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/graph").param("bookId", String.valueOf(bookA))
                        .header(HttpHeaders.AUTHORIZATION, bearer(stranger)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/notes/{id}/links", noteA2).header(HttpHeaders.AUTHORIZATION, bearer(stranger)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/graph").header(HttpHeaders.AUTHORIZATION, bearer(stranger)))
                .andExpect(jsonPath("$.data.nodes", hasSize(0)));
        mvc.perform(get("/api/graph").param("concepts", "0").header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isBadRequest());

        mvc.perform(delete("/api/graph/links/{id}", sameBookLink).header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/graph/links/{id}", sameBookLink).header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/notes/{id}/links", noteA2).header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(jsonPath("$.data", hasSize(0)));
    }

    private long note(long user, long book, String quote) {
        return jdbc.queryForObject("""
                INSERT INTO reading_notes (user_id, book_id, cfi, quote, color, chapter_title)
                VALUES (?, ?, 'epubcfi(/6/2)', ?, 'YELLOW', '第一章') RETURNING id
                """, Long.class, user, book, quote);
    }

    private long concept(long user, String name) {
        return jdbc.queryForObject("""
                INSERT INTO knowledge_concepts (user_id, name, normalized_name) VALUES (?, ?, ?) RETURNING id
                """, Long.class, user, name, name);
    }

    private long source(long user, long book, String column, long ref, boolean indexed) {
        String type = column.equals("note_id") ? "NOTE" : "REFLECTION";
        return jdbc.queryForObject("""
                INSERT INTO knowledge_sources (user_id, book_id, source_type, %s, indexed_at)
                VALUES (?, ?, ?, ?, CASE WHEN ? THEN now() END)
                ON CONFLICT (%s) DO UPDATE SET user_id = EXCLUDED.user_id RETURNING id
                """.formatted(column, column), Long.class, user, book, type, ref, indexed);
    }

    private void mention(long user, long source, long concept) {
        jdbc.update("INSERT INTO knowledge_mentions (source_id, concept_id, user_id) VALUES (?, ?, ?)",
                source, concept, user);
    }

    private long link(long user, long sourceNote, long sourceBook, String type, long target, long targetBook,
                      String key) {
        return jdbc.queryForObject("""
                INSERT INTO knowledge_links (user_id, source_note_id, source_book_id, target_type, target_note_id,
                    target_chunk_id, target_book_id, relation_type, explanation, confidence, origin, dedup_key)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'EXTENDS', '相互延伸', 0.8, 'AUTO', ?) RETURNING id
                """, Long.class, user, sourceNote, sourceBook, type,
                type.equals("NOTE") ? target : null, type.equals("CHUNK") ? target : null, targetBook, key.repeat(64));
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
