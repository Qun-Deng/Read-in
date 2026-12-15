package com.readingagent.modules.note;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.assistant.model.vo.AssistantCitationVO;
import com.readingagent.modules.readingagent.context.EvidenceRegistry;
import com.readingagent.modules.readingagent.context.GranularContextAssembler;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import com.readingagent.modules.readingagent.tool.AgentToolContextKeys;
import com.readingagent.modules.readingagent.tool.ReaderKnowledgeTools;
import io.jsonwebtoken.Jwts;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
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
class NoteCreateIntegrationTest {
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
    @Autowired ReaderKnowledgeTools knowledge;

    @Test
    void preservesHighlightIntentFromCreationThroughFilteringAndAgentPrompts() throws Exception {
        var reader = registerAndLogin("colors_" + shortId());
        var book = seedBook(reader.id(), "夜的图书馆");
        String quote = "只记问题，不记答案。";
        var response = mvc.perform(post("/api/books/{bookId}/notes", book)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reader.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(noteBody("epubcfi(/6/2)", quote, null, "PURPLE", "第一章")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.color").value("PURPLE")).andReturn();
        long id = json.readTree(response.getResponse().getContentAsByteArray()).path("data").path("id").asLong();
        jdbc.update("INSERT INTO reading_reflections (user_id, book_id, spine_index, content) VALUES (?, ?, 1, ?)",
                reader.id(), book, "问题札记");

        var scope = new ResolvedScope(reader.id(), ScopeLevel.LIBRARY, null, null, null, false,
                null, null, null, ZoneOffset.UTC, UUID.randomUUID());
        var registry = new EvidenceRegistry();
        var context = AgentToolContextKeys.create(scope, registry);
        assertThat(knowledge.searchNotesAndReflections("问题", null, null, "purple", 8, context))
                .contains("PURPLE（佳句摘抄）", quote).doesNotContain("问题札记");
        var prompt = new GranularContextAssembler(json).assemble(scope, "我的佳句摘抄", null,
                List.of(), registry, null, null, List.of());
        assertThat(prompt.staticPrefixSystemPrompt()).contains("不代表认同", "RED（存疑 / 反驳）", "GRAY（辅助理解）");
        assertThat(prompt.dynamicUserPrompt()).contains("highlightIntent", "PURPLE（佳句摘抄）", quote);
        assertThat(prompt.hydratedEvidence()).hasSize(1);
        assertThat(AssistantCitationVO.from(prompt.hydratedEvidence().getFirst()).excerpt()).isEqualTo(quote);

        mvc.perform(patch("/api/notes/{id}", id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reader.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("color", "GRAY"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.color").value("GRAY"));
        var next = AgentToolContextKeys.create(scope, new EvidenceRegistry());
        assertThat(knowledge.searchNotesAndReflections(null, book, null, "PURPLE", 8, next))
                .contains("No matching");
        assertThat(knowledge.searchNotesAndReflections(null, book, null, "GRAY", 8, next))
                .contains("GRAY（辅助理解）", quote).doesNotContain("问题札记");
    }

    @Test
    void createsOwnedNotesAndRejectsInvalidOrForeignBookRequests() throws Exception {
        AuthenticatedUser userA = registerAndLogin("note_a_" + shortId());
        AuthenticatedUser userB = registerAndLogin("note_b_" + shortId());
        Long bookId = seedBook(userA.id(), "Note book");

        var created = mvc.perform(post("/api/books/{bookId}/notes", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(noteBody("epubcfi(/6/14)", "Quoted text", "My thought", "YELLOW", "Chapter One")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bookId").value(bookId))
                .andExpect(jsonPath("$.data.cfiRange").value("epubcfi(/6/14)"))
                .andExpect(jsonPath("$.data.quoteText").value("Quoted text"))
                .andExpect(jsonPath("$.data.chapterTitle").value("Chapter One"))
                .andExpect(jsonPath("$.data.noteContent").value("My thought"))
                .andExpect(jsonPath("$.data.color").value("YELLOW"))
                .andExpect(jsonPath("$.data.userId").doesNotExist())
                .andReturn();
        Long noteId = json.readTree(created.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();

        var stored = jdbc.queryForMap(
                "SELECT user_id, cfi, quote, chapter_title, content, color "
                        + "FROM reading_notes WHERE book_id = ?", bookId);
        assertThat(stored.get("user_id")).isEqualTo(userA.id());
        assertThat(stored.get("cfi")).isEqualTo("epubcfi(/6/14)");
        assertThat(stored.get("quote")).isEqualTo("Quoted text");
        assertThat(stored.get("chapter_title")).isEqualTo("Chapter One");
        assertThat(stored.get("content")).isEqualTo("My thought");
        assertThat(stored.get("color")).isEqualTo("YELLOW");

        var outbox = jdbc.queryForMap("""
                SELECT event_key, event_type, status, payload
                FROM domain_outbox
                WHERE event_key = ?
                """, "note-created:" + noteId);
        assertThat(outbox.get("event_type")).isEqualTo("NOTE_CREATED");
        assertThat(outbox.get("status")).isEqualTo("PENDING");
        var payload = json.readTree(outbox.get("payload").toString());
        assertThat(payload.path("noteId").asLong()).isEqualTo(noteId);
        assertThat(payload.path("userId").asLong()).isEqualTo(userA.id());

        mvc.perform(post("/api/books/{bookId}/notes", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(noteBody("epubcfi(/6/14)", "Foreign", "Foreign note", "BLUE", null)))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/books/{bookId}/notes", bookId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(noteBody("epubcfi(/6/14)", "Unauthenticated", null, "GREEN", null)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/books/{bookId}/notes", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(noteBody("epubcfi(/6/14)", "Quoted", null, "PINK", null)))
                .andExpect(status().isBadRequest());
    }

    private String noteBody(String cfiRange, String quoteText, String noteContent,
                            String color, String chapterTitle) throws Exception {
        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("cfiRange", cfiRange);
        body.put("quoteText", quoteText);
        body.put("color", color);
        if (noteContent != null) body.put("noteContent", noteContent);
        if (chapterTitle != null) body.put("chapterTitle", chapterTitle);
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
