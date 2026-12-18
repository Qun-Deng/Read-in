package com.readingagent.modules.echo;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.common.util.JwtUtil;
import com.readingagent.modules.echo.judge.EchoRelationJudge;
import com.readingagent.modules.echo.model.EchoCandidate;
import com.readingagent.modules.echo.model.EchoEvidenceBundle;
import com.readingagent.modules.echo.model.EchoJudgement;
import com.readingagent.modules.echo.model.EchoRelationType;
import com.readingagent.modules.echo.model.RelatedChunkEvidence;
import com.readingagent.modules.echo.model.RelatedNoteEvidence;
import com.readingagent.modules.echo.model.SourceNoteEvidence;
import com.readingagent.modules.echo.service.CrossBookEchoService;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import io.jsonwebtoken.Jwts;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class CrossBookEchoServiceIntegrationTest {
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
    }

    @Autowired CrossBookEchoService echoService;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired MockMvc mvc;
    @Autowired JwtUtil jwtUtil;
    @MockitoBean CrossBookEchoSkill echoSkill;
    @MockitoBean EchoRelationJudge relationJudge;

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Test
    void doesNotWriteWhenEitherSideChangesDuringJudgement() {
        Long user = seedUser();
        Long book = seedBook(user, "Test");
        Long sourceId = seedNote(user, book, "source");
        Long targetId = seedNote(user, book, "target");
        var source = new SourceNoteEvidence(sourceId, book, "Test", "epubcfi(/6/2)", "Chapter", "source", "note");
        var target = new RelatedNoteEvidence(targetId, book, "Test", "epubcfi(/6/2)", "Chapter", "target", "note", 0.8);
        when(echoSkill.collect(sourceId)).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return new EchoEvidenceBundle(source, List.of(target), List.of());
        });
        UserContext.setUserId(user);
        var changed = new java.util.ArrayDeque<>(List.of(targetId, sourceId));
        when(relationJudge.judge(org.mockito.ArgumentMatchers.eq(source), anyList(), anyInt())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            jdbc.update("UPDATE reading_notes SET content='new' WHERE id=?", changed.removeFirst());
            return List.of(new EchoJudgement("NOTE:" + targetId, EchoRelationType.EXTENDS, "test", 0.9));
        });
        assertThat(echoService.evaluateForNote(sourceId)).isZero();
        jdbc.update("UPDATE reading_notes SET content='note' WHERE id=?", targetId);
        assertThat(echoService.evaluateForNote(sourceId)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM knowledge_links WHERE user_id=?", Long.class, user)).isZero();
    }

    @Test
    void writesConfidentJudgementsAsKnowledgeLinksIncludingSameBook() {
        Long user = seedUser();
        Long book = seedBook(user, "Systems");
        Long otherBook = seedBook(user, "Organizations");
        Long sourceNote = seedNote(user, book, "Feedback creates adaptation");
        Long sameBookNote = seedNote(user, book, "Loops stabilise systems");
        Long otherBookNote = seedNote(user, otherBook, "Organizations learn");
        Long weakNote = seedNote(user, otherBook, "Unrelated weak note");
        SourceNoteEvidence source = new SourceNoteEvidence(
                sourceNote, book, "Systems", "epubcfi(/6/2)", "Chapter", "Feedback creates adaptation", "note");
        when(echoSkill.collect(sourceNote)).thenReturn(new EchoEvidenceBundle(source, List.of(
                new RelatedNoteEvidence(sameBookNote, book, "Systems", "epubcfi(/6/2)", "Chapter",
                        "Loops stabilise systems", "note", 0.5),
                new RelatedNoteEvidence(otherBookNote, otherBook, "Organizations", "epubcfi(/6/2)", "Chapter",
                        "Organizations learn", "note", 0.5),
                new RelatedNoteEvidence(weakNote, otherBook, "Organizations", "epubcfi(/6/2)", "Chapter",
                        "Unrelated weak note", "note", 0.1)), List.of()));
        when(relationJudge.judge(org.mockito.ArgumentMatchers.eq(source), anyList(), anyInt())).thenReturn(List.of(
                new EchoJudgement("NOTE:" + sameBookNote, EchoRelationType.EXTENDS, "Loops develop feedback.", 0.9),
                new EchoJudgement("NOTE:" + otherBookNote, EchoRelationType.COMPLEMENT, "Both on learning.", 0.75),
                new EchoJudgement("NOTE:" + weakNote, EchoRelationType.CONTRAST, "Barely related.", 0.3)));
        UserContext.setUserId(user);

        assertThat(echoService.evaluateForNote(sourceNote)).isEqualTo(2);
        assertThat(echoService.evaluateForNote(sourceNote)).isZero();
        assertThat(jdbc.queryForList("""
                SELECT target_note_id FROM knowledge_links
                WHERE user_id = ? AND source_note_id = ? AND origin = 'AUTO' AND removed_at IS NULL
                """, Long.class, user, sourceNote)).containsExactlyInAnyOrder(sameBookNote, otherBookNote);

        jdbc.update("UPDATE knowledge_links SET removed_at = now() WHERE target_note_id = ?", sameBookNote);
        echoService.evaluateForNote(sourceNote);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM knowledge_links WHERE target_note_id = ? AND removed_at IS NULL
                """, Long.class, sameBookNote)).isZero();
    }

    @Test
    void dropsCandidatesTheJudgeInventedAndScopesLinksToTheReader() throws Exception {
        Long user = seedUser();
        Long otherUser = seedUser();
        Long sourceBook = seedBook(user, "Systems");
        Long sourceNote = seedNote(user, sourceBook, "Feedback creates adaptation");
        Long relatedBook = seedBook(user, "Organizations");
        Long relatedChunk = seedChunk(user, relatedBook, "Organizations learn through feedback");
        SourceNoteEvidence source = new SourceNoteEvidence(
                sourceNote, sourceBook, "Systems", "epubcfi(/6/2)", "Chapter", "Feedback creates adaptation", "note");
        RelatedChunkEvidence chunk = new RelatedChunkEvidence(
                relatedChunk, relatedBook, "Organizations", "Organizations learn through feedback",
                new SourceAnchor("Learning", 2, 0, "Organizations learn through feedback"));
        when(echoSkill.collect(sourceNote)).thenReturn(new EchoEvidenceBundle(source, List.of(), List.of(chunk)));
        when(relationJudge.judge(org.mockito.ArgumentMatchers.eq(source), anyList(), anyInt())).thenReturn(List.of(
                new EchoJudgement("CHUNK:" + relatedChunk, EchoRelationType.EXTENDS, "Extends into organizations.", 0.8),
                new EchoJudgement("CHUNK:999999", EchoRelationType.CONTRAST, "Hallucinated candidate.", 0.99)));
        UserContext.setUserId(user);

        assertThat(echoService.evaluateForNote(sourceNote)).isEqualTo(1);
        assertThat(echoService.evaluateForNote(sourceNote)).isZero();
        assertThat(jdbc.queryForList(
                "SELECT target_chunk_id FROM knowledge_links WHERE user_id = ?", Long.class, user))
                .containsExactly(relatedChunk);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM knowledge_links WHERE user_id = ?", Long.class, otherUser)).isZero();

        // 跨书回声 is gone; its relations live in the knowledge graph.
        mvc.perform(get("/api/echoes").header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isNotFound());
    }

    @Test
    void returnsNoSuggestionsAndSkipsTheJudgeWhenEvidenceIsEmpty() {
        Long user = seedUser();
        Long book = seedBook(user, "Only Book");
        Long note = seedNote(user, book, "A private thought");
        SourceNoteEvidence source = new SourceNoteEvidence(
                note, book, "Only Book", "epubcfi(/6/2)", "Chapter",
                "A private thought", null);
        when(echoSkill.collect(note)).thenReturn(new EchoEvidenceBundle(source, List.of(), List.of()));
        UserContext.setUserId(user);

        assertThat(echoService.evaluateForNote(note)).isZero();
        verify(relationJudge, never()).judge(
                org.mockito.ArgumentMatchers.any(), anyList(), anyInt());
    }

    private void assertBusinessCode(Runnable action, int code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.getCode()).isEqualTo(code));
    }

    private String bearer(Long userId) {
        return "Bearer " + jwtUtil.generateToken(userId, "echo_user_" + userId);
    }

    private Long seedUser() {
        return jdbc.queryForObject(
                "INSERT INTO users (username, password_hash) VALUES (?, 'test-hash') RETURNING id",
                Long.class, "echo_service_" + UUID.randomUUID().toString().substring(0, 8));
    }

    private Long seedBook(Long userId, String title) {
        String key = UUID.randomUUID().toString().replace("-", "");
        return jdbc.queryForObject("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size)
                VALUES (?, ?, 'book.epub', ?, ?, 1024) RETURNING id
                """, Long.class, userId, title, "books/" + userId + "/" + key, key + key);
    }

    private Long seedNote(Long userId, Long bookId, String quote) {
        return jdbc.queryForObject("""
                INSERT INTO reading_notes (
                    user_id, book_id, cfi, quote, content, color, chapter_title
                ) VALUES (?, ?, 'epubcfi(/6/2)', ?, 'note', 'YELLOW', 'Chapter')
                RETURNING id
                """, Long.class, userId, bookId, quote);
    }

    private Long seedChunk(Long userId, Long bookId, String content) throws Exception {
        jdbc.update("""
                INSERT INTO parse_jobs (user_id, book_id, status, embedding_model)
                VALUES (?, ?, 'READY', 'test-model')
                ON CONFLICT (book_id) DO UPDATE SET status='READY', embedding_model='test-model'
                """, userId, bookId);
        SourceAnchor anchor = new SourceAnchor("Learning", 2, 0, content);
        String vector = "[" + String.join(",", java.util.Collections.nCopies(1536, "0")) + "]";
        return jdbc.queryForObject("""
                INSERT INTO book_chunks (
                    user_id, book_id, chunk_index, chapter_title, anchor_json,
                    content, embedding, embedding_model
                ) VALUES (?, ?, 0, 'Learning', CAST(? AS jsonb), ?, CAST(? AS vector), 'test-model')
                RETURNING id
                """, Long.class, userId, bookId, json.writeValueAsString(anchor), content, vector);
    }

}
