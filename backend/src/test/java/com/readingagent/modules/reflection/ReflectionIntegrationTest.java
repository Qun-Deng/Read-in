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

    @Test
    void keepsOnlyTheOriginalEvidenceAcrossEditedRetriesAndDeletion() throws Exception {
        var reader = registerAndLogin("source_" + shortId());
        var other = registerAndLogin("wrong_" + shortId());
        long a = seedBook(reader.id(), "Book A");
        long b = seedBook(reader.id(), "Book B");
        long first = chunk(reader.id(), a);
        long second = chunk(reader.id(), b);
        UUID origin = UUID.randomUUID();
        long session = jdbc.queryForObject("INSERT INTO chat_sessions(user_id,book_id) VALUES (?,?) RETURNING id",
                Long.class, reader.id(), a);
        jdbc.update("""
                INSERT INTO chat_messages(session_id,user_id,request_id,role,status,content,scope_level,spoiler_guard,
                                          max_chunk_index,agent_visible_chars)
                VALUES (?,?,?,'USER','COMPLETED','问题','READ_SO_FAR',true,1,2)
                """, session, reader.id(), origin);
        long answer = answer(reader.id(), session, origin, null);
        cite(reader.id(), answer, first, "C1");
        cite(reader.id(), answer, second, "C2");
        String path = "/api/books/" + a + "/reflections/from-answer";
        UUID save = UUID.randomUUID();
        var body = new LinkedHashMap<String,Object>(Map.of("saveId", save, "requestId", origin, "content", "我的正文"));
        submit(other, path, body).andExpect(status().isConflict());
        jdbc.update("UPDATE chat_messages SET agent_visible_chars=1 WHERE request_id=? AND role='USER'", origin);
        submit(reader, path, body).andExpect(status().isConflict());
        jdbc.update("UPDATE chat_messages SET agent_visible_chars=2 WHERE request_id=? AND role='USER'", origin);
        submit(reader, path.replace("/" + a + "/", "/" + b + "/"), body).andExpect(status().isConflict());
        long id = idOf(submit(reader, path, body).andExpect(status().isOk()));
        body.put("content", "不要覆盖");
        submit(reader, path, body).andExpect(jsonPath("$.data.content").value("我的正文"));
        body.put("saveId", UUID.randomUUID());
        assertThat(idOf(submit(reader, path, body))).isNotEqualTo(id);
        String sources = "/api/reflections/" + id + "/sources";
        mvc.perform(get(sources).header(HttpHeaders.AUTHORIZATION, bearer(other))).andExpect(status().isNotFound());
        mvc.perform(get(sources).header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].excerpt").value("可见"));

        UUID draft = UUID.randomUUID();
        long library = jdbc.queryForObject("INSERT INTO chat_sessions(user_id,scope) VALUES (?,'LIBRARY') RETURNING id",
                Long.class, reader.id());
        var link = Map.of("step", "DRAFT", "allowShelf", true, "useHighlights", false, "originRequestId", origin,
                "sourceBookId", a, "targetBookId", b);
        jdbc.update("""
                INSERT INTO chat_messages(session_id,user_id,request_id,role,status,content,reading_link)
                VALUES (?,?,?,'USER','COMPLETED','整理',?::jsonb)
                """, library, reader.id(), draft, json.writeValueAsString(link));
        var payload = Map.of("bookId", a, "content", "模型草稿", "linked", true);
        long card = answer(reader.id(), library, draft, json.writeValueAsString(
                java.util.List.of(Map.of("type", "DRAFT_REFLECTION", "payload", payload))));
        cite(reader.id(), card, first, "C1");
        cite(reader.id(), card, second, "C2");
        var edit = new LinkedHashMap<String,Object>(Map.of("requestId", draft, "actionIndex", 0,
                "type", "DRAFT_REFLECTION", "payload", payload, "editedContent", "读者定稿"));
        String confirm = "/api/agent/proposals/confirm";
        jdbc.update("UPDATE chat_messages SET updated_at=now()-interval '16 minutes' WHERE id=?", card);
        submit(reader, confirm, edit).andExpect(status().isConflict());
        jdbc.update("UPDATE chat_messages SET updated_at=now() WHERE id=?", card);
        edit.put("payload", Map.of("bookId", b, "content", "伪造", "linked", true));
        submit(reader, confirm, edit).andExpect(status().isConflict());
        edit.put("payload", payload);
        submit(reader, confirm, edit).andExpect(status().isOk());
        jdbc.update("UPDATE chat_sessions SET reading_link_closed=true WHERE id=?", library);
        edit.put("editedContent", "网络重试");
        submit(reader, confirm, edit).andExpect(status().isOk());
        long linked = jdbc.queryForObject("SELECT reflection_id FROM reflection_origins WHERE request_id=?", Long.class, draft);
        assertThat(jdbc.queryForObject("SELECT content FROM reading_reflections WHERE id=?", String.class, linked))
                .isEqualTo("读者定稿");
        mvc.perform(get("/api/reflections/" + linked + "/sources").header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[1].bookId").value(b));

        jdbc.update("DELETE FROM book_chunks WHERE id=?", first);
        mvc.perform(get(sources).header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(jsonPath("$.data[0].excerpt").doesNotExist());
        body.put("saveId", UUID.randomUUID());
        submit(reader, path, body).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM reading_reflections WHERE user_id=?", Long.class, reader.id()))
                .isEqualTo(3);
    }

    private long chunk(long owner, long book) {
        return jdbc.queryForObject("""
                INSERT INTO book_chunks(user_id,book_id,chunk_index,anchor_json,content,embedding_model)
                VALUES (?,?,1,'{"spineIndex":2}','可见不可见','test') RETURNING id
                """, Long.class, owner, book);
    }

    private long answer(long owner, long session, UUID request, String actions) {
        return jdbc.queryForObject("""
                INSERT INTO chat_messages(session_id,user_id,request_id,role,status,content,actions)
                VALUES (?,?,?,'ASSISTANT','COMPLETED','回答',?::jsonb) RETURNING id
                """, Long.class, session, owner, request, actions);
    }

    private void cite(long owner, long answer, long chunk, String label) {
        jdbc.update("""
                INSERT INTO chat_message_citations(message_id,user_id,chunk_id,citation_label,agent_excerpt)
                VALUES (?,?,?,?,'可见')
                """, answer, owner, chunk, label);
    }

    private ResultActions submit(AuthenticatedUser user, String path, Object body) throws Exception {
        return mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, bearer(user))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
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
