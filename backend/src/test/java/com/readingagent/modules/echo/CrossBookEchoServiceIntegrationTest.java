package com.readingagent.modules.echo;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.common.util.JwtUtil;
import com.readingagent.modules.echo.judge.EchoRelationJudge;
import com.readingagent.modules.echo.mapper.CrossBookEchoMapper;
import com.readingagent.modules.echo.model.EchoCandidate;
import com.readingagent.modules.echo.model.EchoEvidenceBundle;
import com.readingagent.modules.echo.model.EchoJudgement;
import com.readingagent.modules.echo.model.EchoRelationType;
import com.readingagent.modules.echo.model.EchoStatus;
import com.readingagent.modules.echo.model.RelatedChunkEvidence;
import com.readingagent.modules.echo.model.RelatedNoteEvidence;
import com.readingagent.modules.echo.model.SourceNoteEvidence;
import com.readingagent.modules.echo.model.vo.CrossBookEchoVO;
import com.readingagent.modules.echo.service.CrossBookEchoService;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import io.jsonwebtoken.Jwts;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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
import org.springframework.transaction.annotation.Transactional;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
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
    @Autowired CrossBookEchoMapper echoMapper;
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
    void writesConfidentJudgementsAsKnowledgeLinksIncludingSameBook() {
        Long user = seedUser();
        Long book = seedBook(user, "Systems");
        Long otherBook = seedBook(user, "Organizations");
        Long sourceNote = seedNote(user, book, "Feedback creates adaptation");
        Long sameBookNote = seedNote(user, book, "Loops stabilise systems");
        Long otherBookNote = seedNote(user, otherBook, "Organizations learn");
        Long weakNote = seedNote(user, otherBook, "Unrelated weak note");
        SourceNoteEvidence source = new SourceNoteEvidence(
                sourceNote, book, "Systems", "epubcfi(/6/2)", "Chapter", "Feedback creates adaptation", null);
        when(echoSkill.collect(sourceNote)).thenReturn(new EchoEvidenceBundle(source, List.of(
                new RelatedNoteEvidence(sameBookNote, book, "Systems", "epubcfi(/6/6)", "Loops",
                        "Loops stabilise systems", null, 0.5),
                new RelatedNoteEvidence(otherBookNote, otherBook, "Organizations", "epubcfi(/6/4)", "Learning",
                        "Organizations learn", null, 0.5),
                new RelatedNoteEvidence(weakNote, otherBook, "Organizations", "epubcfi(/6/8)", "Other",
                        "Unrelated weak note", null, 0.1)), List.of()));
        when(relationJudge.judge(org.mockito.ArgumentMatchers.eq(source), anyList(), anyInt())).thenReturn(List.of(
                new EchoJudgement("NOTE:" + sameBookNote, EchoRelationType.EXTENDS, "Loops develop feedback.", 0.9),
                new EchoJudgement("NOTE:" + otherBookNote, EchoRelationType.COMPLEMENT, "Both on learning.", 0.75),
                new EchoJudgement("NOTE:" + weakNote, EchoRelationType.CONTRAST, "Barely related.", 0.3)));
        UserContext.setUserId(user);

        List<CrossBookEchoVO> echoes = echoService.evaluateForNote(sourceNote);
        echoService.evaluateForNote(sourceNote);

        // 跨书回声 keeps cross-book suggestions only; the graph gets every confident relation.
        assertThat(echoes).extracting(CrossBookEchoVO::status).hasSize(2);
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
    void judgesWhitelistedCandidatesDeduplicatesAndReviewsSuggestions() throws Exception {
        Long user = seedUser();
        Long otherUser = seedUser();
        Long sourceBook = seedBook(user, "Systems");
        Long sourceNote = seedNote(user, sourceBook, "Feedback creates adaptation");
        Long relatedBook = seedBook(user, "Organizations");
        Long relatedNote = seedNote(user, relatedBook, "Feedback enables organizational learning");
        Long relatedChunk = seedChunk(user, relatedBook, "Organizations learn through feedback");
        seedBook(otherUser, "Foreign");
        long sourceNoteId = sourceNote;
        SourceNoteEvidence source = new SourceNoteEvidence(
                sourceNoteId, sourceBook, "Systems", "epubcfi(/6/2)", "Chapter",
                "Feedback creates adaptation", null);
        RelatedNoteEvidence note = new RelatedNoteEvidence(
                relatedNote, relatedBook, "Organizations", "epubcfi(/6/4)",
                "Learning", "Feedback enables organizational learning", null, 0.8);
        RelatedChunkEvidence chunk = new RelatedChunkEvidence(
                relatedChunk, relatedBook, "Organizations",
                "Organizations learn through feedback",
                new SourceAnchor("Learning", 2, 0, "Organizations learn through feedback"));
        when(echoSkill.collect(sourceNoteId)).thenReturn(
                new EchoEvidenceBundle(source, List.of(note), List.of(chunk)));
        when(relationJudge.judge(org.mockito.ArgumentMatchers.eq(source),
                anyList(), anyInt())).thenReturn(List.of(
                new EchoJudgement("NOTE:" + relatedNote,
                        EchoRelationType.COMPLEMENT, "Both describe feedback as learning."),
                new EchoJudgement("CHUNK:" + relatedChunk,
                        EchoRelationType.EXTENDS, "The chunk extends the source into organizations."),
                new EchoJudgement("CHUNK:999999",
                        EchoRelationType.CONTRAST, "Hallucinated candidate must be removed.")));
        UserContext.setUserId(user);

        List<CrossBookEchoVO> first = echoService.evaluateForNote(sourceNoteId);
        List<CrossBookEchoVO> repeated = echoService.evaluateForNote(sourceNoteId);

        assertThat(first).hasSize(2);
        assertThat(first).extracting(CrossBookEchoVO::status)
                .containsOnly(EchoStatus.PENDING);
        assertThat(repeated).isEmpty();
        assertThat(echoService.list(sourceBook, EchoStatus.PENDING)).hasSize(2);

        CrossBookEchoVO saved = echoService.save(first.getFirst().id());
        assertThat(saved.status()).isEqualTo(EchoStatus.SAVED);
        assertThat(echoService.save(saved.id()).status()).isEqualTo(EchoStatus.SAVED);

        CrossBookEchoVO ignored = echoService.ignore(first.get(1).id());
        assertThat(ignored.status()).isEqualTo(EchoStatus.IGNORED);
        assertThat(ignored.ignoredUntil()).isAfter(ignored.createdAt());
        OffsetDateTime repeatedIgnoredUntil = echoService.ignore(ignored.id()).ignoredUntil();
        assertThat(Math.abs(Duration.between(
                ignored.ignoredUntil(), repeatedIgnoredUntil).toNanos()))
                .isLessThan(1_000);

        UserContext.setUserId(otherUser);
        assertBusinessCode(() -> echoService.get(saved.id()), 404);
        assertBusinessCode(() -> echoService.save(saved.id()), 404);
        assertThat(echoService.list(null, EchoStatus.PENDING)).isEmpty();

        mvc.perform(get("/api/echoes")
                        .param("status", "SAVED")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].status").value("SAVED"));
        mvc.perform(get("/api/echoes")
                        .param("status", "IGNORED")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].status").value("IGNORED"));
        mvc.perform(get("/api/echoes")
                        .header(HttpHeaders.AUTHORIZATION, bearer(otherUser)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(post("/api/echoes/{echoId}/save", saved.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(otherUser)))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/echoes/{echoId}/ignore", saved.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isConflict());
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

        assertThat(echoService.evaluateForNote(note)).isEmpty();
        verify(relationJudge, never()).judge(
                org.mockito.ArgumentMatchers.any(), anyList(), anyInt());
    }

    @Test
    void pendingReviewTransitionsAreConditionalAndUserScoped() {
        Long user = seedUser();
        Long otherUser = seedUser();
        Long sourceBook = seedBook(user, "Source");
        Long sourceNote = seedNote(user, sourceBook, "Source quote");
        Long candidateBook = seedBook(user, "Candidate");
        Long candidateNote = seedNote(user, candidateBook, "Candidate quote");
        Long savedEcho = seedEcho(user, sourceBook, sourceNote, candidateNote, "a".repeat(64));
        Long ignoredEcho = seedEcho(user, sourceBook, sourceNote, candidateNote, "b".repeat(64));
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        assertThat(echoMapper.markSavedIfPending(savedEcho, otherUser, now)).isZero();
        assertThat(echoMapper.markSavedIfPending(savedEcho, user, now)).isEqualTo(1);
        assertThat(echoMapper.markIgnoredIfPending(
                savedEcho, user, now, now.plusDays(30))).isZero();
        assertThat(echoStatus(savedEcho)).isEqualTo("SAVED");

        assertThat(echoMapper.markIgnoredIfPending(
                ignoredEcho, user, now, now.plusDays(30))).isEqualTo(1);
        assertThat(echoMapper.markSavedIfPending(ignoredEcho, user, now)).isZero();
        assertThat(echoStatus(ignoredEcho)).isEqualTo("IGNORED");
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

    private Long seedEcho(
            Long userId,
            Long sourceBookId,
            Long sourceNoteId,
            Long candidateNoteId,
            String dedupKey) {
        return jdbc.queryForObject("""
                INSERT INTO cross_book_echoes (
                    user_id, source_note_id, source_book_id, candidate_type,
                    candidate_note_id, relation_type, explanation, status, dedup_key
                ) VALUES (?, ?, ?, 'NOTE', ?, 'COMPLEMENT', 'Grounded comparison', 'PENDING', ?)
                RETURNING id
                """, Long.class, userId, sourceNoteId, sourceBookId, candidateNoteId, dedupKey);
    }

    private String echoStatus(Long echoId) {
        return jdbc.queryForObject(
                "SELECT status FROM cross_book_echoes WHERE id = ?", String.class, echoId);
    }
}
