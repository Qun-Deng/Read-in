package com.readingagent.modules.profile;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.profile.evidence.ReaderProfileEvidenceSkill;
import com.readingagent.modules.profile.evidence.model.ProfileEvidenceBundle;
import com.readingagent.modules.profile.evidence.model.ProfileEvidenceType;
import io.jsonwebtoken.Jwts;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Testcontainers
class ReaderProfileEvidenceSkillIntegrationTest {
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired ReaderProfileEvidenceSkill skill;

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Test
    void collectsOnlyOwnedDeterministicEvidenceAndSavedEchoes() {
        Long owner = seedUser();
        Long other = seedUser();
        Long firstBook = seedBook(owner, "时间与记忆");
        Long secondBook = seedBook(owner, "城市的尺度");
        Long foreignBook = seedBook(other, "别人的书");
        seedSession(owner, firstBook, 900, "2026-12-01T21:15:00");
        seedSession(owner, secondBook, 600, "2026-12-02T08:30:00");
        seedSession(other, foreignBook, 7_200, "2026-12-03T01:00:00");
        jdbc.update("""
                INSERT INTO reading_progress (
                    user_id, book_id, cfi, progress_percent, client_updated_at
                ) VALUES (?, ?, 'epubcfi(/6/4)', 42.5, CURRENT_TIMESTAMP)
                """, owner, firstBook);
        Long sourceNote = seedNote(owner, firstBook, "时间不是刻度，而是经历。", "这让我想到记忆的重量。");
        Long candidateNote = seedNote(owner, secondBook, "城市也通过记忆形成尺度。", "空间与时间是同一条线索。");
        Long foreignNote = seedNote(other, foreignBook, "不应出现的证据", "foreign");
        Long savedEcho = seedEcho(owner, sourceNote, candidateNote, "SAVED", "COMPLEMENT",
                "两本书都在讨论记忆。");
        seedEcho(owner, sourceNote, candidateNote, "IGNORED", "CONTRAST",
                "模型生成但未确认的解释");

        UserContext.setUserId(owner);
        ProfileEvidenceBundle bundle = skill.collect();

        assertThat(bundle.readingBehavior().totalSessions()).isEqualTo(2);
        assertThat(bundle.readingBehavior().activeDays()).isEqualTo(2);
        assertThat(bundle.readingBehavior().averageSessionSeconds()).isEqualTo(750);
        assertThat(bundle.readingBehavior().preferredHour()).isEqualTo(21);
        assertThat(bundle.books()).extracting(book -> book.bookId())
                .containsExactly(firstBook, secondBook);
        assertThat(bundle.books().getFirst().progressPercent())
                .isEqualByComparingTo(new BigDecimal("42.50"));
        assertThat(bundle.notes()).extracting(note -> note.noteId())
                .containsExactly(candidateNote, sourceNote)
                .doesNotContain(foreignNote);
        assertThat(bundle.echoes()).extracting(echo -> echo.echoId()).containsExactly(savedEcho);
        assertThat(bundle.references()).extracting(ref -> ref.type())
                .contains(ProfileEvidenceType.READING_SESSION, ProfileEvidenceType.BOOK,
                        ProfileEvidenceType.NOTE, ProfileEvidenceType.SAVED_ECHO);
        assertThat(bundle.references()).extracting(ref -> ref.key())
                .doesNotContain("N:" + foreignNote, "B:" + foreignBook);
    }

    @Test
    void returnsAnEmptyBundleAndRequiresUserContext() {
        Long user = seedUser();
        UserContext.setUserId(user);
        ProfileEvidenceBundle bundle = skill.collect();
        assertThat(bundle.isEmpty()).isTrue();

        UserContext.clear();
        assertThatThrownBy(skill::collect).isInstanceOfSatisfying(
                BusinessException.class,
                exception -> assertThat(exception.getCode()).isEqualTo(401));
    }

    private Long seedUser() {
        return jdbc.queryForObject(
                "INSERT INTO users (username, password_hash) VALUES (?, 'test-hash') RETURNING id",
                Long.class, "profile_evidence_" + UUID.randomUUID().toString().substring(0, 8));
    }

    private Long seedBook(Long userId, String title) {
        String key = UUID.randomUUID().toString().replace("-", "");
        return jdbc.queryForObject("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size)
                VALUES (?, ?, ?, ?, ?, 1024)
                RETURNING id
                """, Long.class, userId, title, title + ".epub",
                "books/" + userId + "/" + key, key + key);
    }

    private void seedSession(Long userId, Long bookId, int seconds, String localStart) {
        LocalDateTime local = LocalDateTime.parse(localStart);
        OffsetDateTime startedAt = local.atOffset(ZoneOffset.ofHours(8));
        jdbc.update("""
                INSERT INTO reading_sessions (
                    user_id, book_id, client_session_id, started_at, read_date,
                    local_started_at, duration_seconds
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """, userId, bookId, UUID.randomUUID(), startedAt, local.toLocalDate(), local, seconds);
    }

    private Long seedNote(Long userId, Long bookId, String quote, String content) {
        return jdbc.queryForObject("""
                INSERT INTO reading_notes (
                    user_id, book_id, cfi, quote, chapter_title, content, color
                ) VALUES (?, ?, 'epubcfi(/6/4)', ?, '记忆', ?, 'BLUE')
                RETURNING id
                """, Long.class, userId, bookId, quote, content);
    }

    private Long seedEcho(
            Long userId,
            Long sourceNote,
            Long candidateNote,
            String status,
            String relation,
            String explanation) {
        String dedup = UUID.randomUUID().toString().replace("-", "")
                + UUID.randomUUID().toString().replace("-", "");
        return jdbc.queryForObject("""
                INSERT INTO cross_book_echoes (
                    user_id, source_note_id, source_book_id, candidate_type,
                    candidate_note_id, relation_type, explanation, status, dedup_key,
                    saved_at, ignored_at, ignored_until
                ) SELECT ?, ?, rn.book_id, 'NOTE', ?, ?, ?, ?, ?,
                         CASE WHEN ? = 'SAVED' THEN CURRENT_TIMESTAMP END,
                         CASE WHEN ? = 'IGNORED' THEN CURRENT_TIMESTAMP END,
                         CASE WHEN ? = 'IGNORED' THEN CURRENT_TIMESTAMP + INTERVAL '30 days' END
                  FROM reading_notes rn WHERE rn.id = ? AND rn.user_id = ?
                RETURNING id
                """, Long.class, userId, sourceNote, candidateNote, relation, explanation,
                status, dedup, status, status, status, sourceNote, userId);
    }
}
