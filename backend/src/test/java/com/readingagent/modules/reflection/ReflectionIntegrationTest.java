package com.readingagent.modules.reflection;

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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class ReflectionIntegrationTest {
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
    void createsListsUpdatesAndDeletesOwnedReflections() throws Exception {
        AuthenticatedUser reader = registerAndLogin("refl_a_" + shortId());
        Long bookA = seedBook(reader.id(), "Reflection book A");
        Long bookB = seedBook(reader.id(), "Reflection book B");

        long chapterId = idOf(create(reader.token(), bookA, 3, "第三章 夜航", "  第三章读完，想到了很多。  ")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bookTitle").value("Reflection book A"))
                .andExpect(jsonPath("$.data.spineIndex").value(3))
                .andExpect(jsonPath("$.data.chapterTitle").value("第三章 夜航"))
                .andExpect(jsonPath("$.data.content").value("第三章读完，想到了很多。")));
        // A whole-book reflection ignores any chapter title sent with it.
        create(reader.token(), bookA, null, "ignored", "全书读后。")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.spineIndex").doesNotExist())
                .andExpect(jsonPath("$.data.chapterTitle").doesNotExist());
        create(reader.token(), bookB, null, null, "另一本书。").andExpect(status().isOk());

        mvc.perform(get("/api/reflections").param("size", "2").header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.pages").value(2))
                .andExpect(jsonPath("$.data.records.length()").value(2))
                .andExpect(jsonPath("$.data.records[0].content").value("另一本书。"));
        mvc.perform(get("/api/reflections").param("bookId", bookA.toString()).header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));

        // Saving queues the reflection for concept indexing in the knowledge graph.
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM knowledge_sources WHERE reflection_id = ?", Long.class, chapterId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM domain_outbox
                WHERE event_type = 'KNOWLEDGE_SOURCE_SAVED' AND payload ->> 'refId' = ?
                """, Long.class, String.valueOf(chapterId))).isEqualTo(1);

        mvc.perform(patch("/api/reflections/{id}", chapterId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("content", "改写后的札记"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").value("改写后的札记"))
                .andExpect(jsonPath("$.data.spineIndex").value(3));
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM domain_outbox
                WHERE event_type = 'KNOWLEDGE_SOURCE_SAVED' AND payload ->> 'refId' = ?
                """, Long.class, String.valueOf(chapterId))).isEqualTo(2);

        mvc.perform(delete("/api/reflections/{id}", chapterId).header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/reflections/{id}", chapterId).header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isNotFound());

        // Deleting the book removes its reflections.
        jdbc.update("DELETE FROM books WHERE id = ?", bookA);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reading_reflections WHERE book_id = ?", Long.class, bookA)).isZero();
    }

    @Test
    void isolatesReadersAndValidatesInput() throws Exception {
        AuthenticatedUser owner = registerAndLogin("refl_o_" + shortId());
        AuthenticatedUser other = registerAndLogin("refl_x_" + shortId());
        Long book = seedBook(owner.id(), "Private book");
        long id = idOf(create(owner.token(), book, null, null, "我的札记").andExpect(status().isOk()));

        create(other.token(), book, null, null, "闯入").andExpect(status().isNotFound());
        mvc.perform(get("/api/reflections").param("bookId", book.toString()).header(HttpHeaders.AUTHORIZATION, bearer(other)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/reflections").header(HttpHeaders.AUTHORIZATION, bearer(other)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(patch("/api/reflections/{id}", id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(other))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("content", "篡改"))))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/reflections/{id}", id).header(HttpHeaders.AUTHORIZATION, bearer(other)))
                .andExpect(status().isNotFound());

        create(owner.token(), book, null, null, "   ").andExpect(status().isBadRequest());
        create(owner.token(), book, -1, null, "负数章节").andExpect(status().isBadRequest());
        create(owner.token(), book, null, null, "长".repeat(10_001)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/reflections").param("size", "51").header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/reflections")).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT content FROM reading_reflections WHERE id = ?", String.class, id))
                .isEqualTo("我的札记");
    }

    @Test
    void searchesAllMaterialsBeforePagingEvenWithoutAnIndex() throws Exception {
        var owner = registerAndLogin("mat_" + shortId());
        var other = registerAndLogin("other_" + shortId());
        long book = seedBook(owner.id(), "Materials");
        long second = seedBook(owner.id(), "Other");
        String path = "/api/books/" + book + "/materials";
        mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(jsonPath("$.data.emptyBook").value(true));
        jdbc.update("""
                INSERT INTO reading_notes(user_id,book_id,quote,content,chapter_title)
                SELECT ?, ?, '摘录' || i, CASE WHEN i=1 THEN '100%读过' END, '第一章' FROM generate_series(1,101) i
                """, owner.id(), book);
        create(owner.token(), second, null, null, "100%读过");
        long id = idOf(create(owner.token(), book, 2, "第二章", "100%读过"));
        mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer(owner)).param("page", "6"))
                .andExpect(jsonPath("$.data.results.total").value(102))
                .andExpect(jsonPath("$.data.results.records[1].note.quoteText").value("摘录1"));
        mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer(owner)).param("q", "%"))
                .andExpect(jsonPath("$.data.results.total").value(2));
        mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer(owner)).param("kind", "ANNOTATION")
                        .param("chapter", "第一章"))
                .andExpect(jsonPath("$.data.results.total").value(1));
        mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer(owner)).param("color", "BLUE"))
                .andExpect(jsonPath("$.data.results.total").value(1));
        mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer(other))).andExpect(status().isNotFound());
        String star = path + "/REFLECTION/" + id + "/favorite?value=true";
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(star)
                .header(HttpHeaders.AUTHORIZATION, bearer(other))).andExpect(status().isNotFound());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(star)
                .header(HttpHeaders.AUTHORIZATION, bearer(owner))).andExpect(status().isOk());
        mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, bearer(owner)).param("favorites", "true"))
                .andExpect(jsonPath("$.data.results.records[0].reflection.id").value(id));
    }

    private ResultActions create(String token, Long bookId, Integer spineIndex, String chapterTitle, String content)
            throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("spineIndex", spineIndex);
        body.put("chapterTitle", chapterTitle);
        body.put("content", content);
        return mvc.perform(post("/api/books/{bookId}/reflections", bookId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)));
    }

    private long idOf(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray()).path("data").path("id").asLong();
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
