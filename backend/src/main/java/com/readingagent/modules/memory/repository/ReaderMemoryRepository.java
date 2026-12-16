package com.readingagent.modules.memory.repository;

import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.assistant.tool.TextSimilarity;
import com.readingagent.modules.memory.model.MemoryType;
import com.readingagent.modules.memory.model.ReaderMemoryVO;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Array;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ReaderMemoryRepository {

    public record SessionSummary(String summary, Long throughMessageId) {
    }

    public record IndexedHistoryMessage(long id, String role, String content) {
        public HistoryMessage toHistoryMessage() {
            return new HistoryMessage(role, content);
        }
    }

    private final JdbcTemplate jdbc;

    public ReaderMemoryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // Serialize brief compilation, automatic inserts and reader decisions per reader, never model calls.
    public void lock(long userId) {
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(-?::bigint)", Object.class, userId);
    }

    public List<ReaderMemoryVO> managed(long userId) {
        return jdbc.query("""
                SELECT id, memory_type, content, source_session_id, book_ids, salience, last_accessed_at, created_at, status
                FROM reader_memories WHERE user_id=? AND valid_until IS NULL AND status IN ('ACTIVE','DISABLED')
                ORDER BY updated_at DESC, id DESC
                """, (rs, i) -> mapMemory(rs, "DISABLED".equals(rs.getString("status"))), userId);
    }

    public boolean setEnabled(long userId, long id, boolean enabled) {
        lock(userId);
        return jdbc.update("""
                UPDATE reader_memories SET status=?, updated_at=now()
                WHERE id=? AND user_id=? AND status IN ('ACTIVE','DISABLED') AND valid_until IS NULL
                """, enabled ? "ACTIVE" : "DISABLED", id, userId) > 0;
    }

    public List<ReaderMemoryVO> listActive(long userId, int limit) {
        int bounded = Math.max(1, Math.min(limit, 100));
        return jdbc.query("""
                SELECT id, memory_type, content, source_session_id, book_ids, salience, last_accessed_at, created_at
                FROM reader_memories
                WHERE user_id = ? AND status = 'ACTIVE' AND valid_until IS NULL
                ORDER BY updated_at DESC, id DESC
                LIMIT ?
                """, (rs, i) -> mapMemory(rs), userId, bounded);
    }

    private List<ReaderMemoryVO> activePreferences(long userId) {
        return jdbc.query("""
                SELECT id, memory_type, content, source_session_id, book_ids, salience, last_accessed_at, created_at
                FROM reader_memories WHERE user_id=? AND status='ACTIVE' AND valid_until IS NULL
                AND memory_type='PREFERENCE_HINT' ORDER BY updated_at DESC, id DESC LIMIT 100
                """, (rs, i) -> mapMemory(rs), userId);
    }

    public List<ReaderMemoryVO> recallPreferences(long userId, String question) {
        var topic = PreferenceRecall.topic(question);
        return topic == null ? List.of() : topic.current(activePreferences(userId));
    }

    public List<ReaderMemoryVO> recall(long userId, String query, String embeddingLiteral, int limit) {
        return recall(userId, query, embeddingLiteral, null, limit);
    }

    public List<ReaderMemoryVO> recall(
            long userId, String query, String embeddingLiteral, Long activeBookId, int limit) {
        List<ReaderMemoryVO> recalled = searchActive(userId, query, embeddingLiteral, activeBookId, limit);
        var topic = PreferenceRecall.topic(query);
        if (topic != null) {
            var preferences = activePreferences(userId);
            recalled = topic.merge(query, activeBookId, preferences, recalled, Math.max(1, Math.min(limit, 10)));
        }
        if (!recalled.isEmpty()) {
            List<Long> ids = recalled.stream().map(ReaderMemoryVO::id).toList();
            jdbc.update("""
                    UPDATE reader_memories
                    SET last_accessed_at = now()
                    WHERE user_id = ? AND id = ANY(?)
                    """, userId, ids.toArray(Long[]::new));
        }
        return recalled;
    }

    /**
     * Read-only Top-K similarity search over currently valid active memories for Mem0 4-state
     * resolution (does not mutate {@code last_accessed_at}).
     */
    public List<ReaderMemoryVO> findSimilarActive(
            long userId, String query, String embeddingLiteral, int limit) {
        return searchActive(userId, query, embeddingLiteral, null, limit);
    }

    private List<ReaderMemoryVO> searchActive(
            long userId, String query, String embeddingLiteral, Long activeBookId, int limit) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        int bounded = Math.max(1, Math.min(limit, 10));
        if (embeddingLiteral != null && !embeddingLiteral.isBlank()) {
            if (activeBookId != null) {
                return jdbc.query("""
                        SELECT id, memory_type, content, source_session_id, book_ids, salience, last_accessed_at, created_at
                        FROM reader_memories
                        WHERE user_id = ? AND status = 'ACTIVE' AND valid_until IS NULL
                        ORDER BY (
                            (
                                CASE WHEN embedding IS NOT NULL
                                     THEN GREATEST(0.0, 1.0 - (embedding <=> CAST(? AS vector))) * 0.65
                                     ELSE word_similarity(lower(?), lower(content)) * 0.65 END
                                + exp(-GREATEST(0.0, EXTRACT(EPOCH FROM (now() - COALESCE(last_accessed_at, created_at)))) / 5184000.0) * 0.20
                                + CASE WHEN ? = ANY(book_ids) THEN 0.15 ELSE 0.0 END
                            ) * salience::double precision
                        ) DESC, id DESC
                        LIMIT ?
                        """, (rs, i) -> mapMemory(rs), userId, embeddingLiteral, query.trim(), activeBookId, bounded);
            }
            return jdbc.query("""
                    SELECT id, memory_type, content, source_session_id, book_ids, salience, last_accessed_at, created_at
                    FROM reader_memories
                    WHERE user_id = ? AND status = 'ACTIVE' AND valid_until IS NULL
                    ORDER BY (
                        (
                            CASE WHEN embedding IS NOT NULL
                                 THEN GREATEST(0.0, 1.0 - (embedding <=> CAST(? AS vector))) * 0.65
                                 ELSE 0.0 END
                            + word_similarity(lower(?), lower(content)) * 0.35
                        )
                        * salience::double precision
                        * exp(-GREATEST(0.0, EXTRACT(EPOCH FROM (now() - COALESCE(last_accessed_at, created_at)))) / 5184000.0)
                    ) DESC, id DESC
                    LIMIT ?
                    """, (rs, i) -> mapMemory(rs), userId, embeddingLiteral, query.trim(), bounded);
        }
        Instant now = Instant.now();
        List<ReaderMemoryVO> active = listActive(userId, 100);
        record Scored(ReaderMemoryVO memory, double score) {
        }
        return active.stream()
                .map(memory -> {
                    double lexical = Math.max(
                            TextSimilarity.score(query, memory.content()),
                            TextSimilarity.score(memory.content(), query));
                    boolean sameBook = activeBookId != null && memory.bookIds() != null
                            && memory.bookIds().contains(activeBookId);
                    if (lexical < 0.08 && !sameBook) {
                        return new Scored(memory, 0.0);
                    }
                    OffsetDateTime refTime = memory.lastAccessedAt() != null
                            ? memory.lastAccessedAt() : memory.createdAt();
                    double ageSeconds = refTime == null ? 0.0
                            : Math.max(0.0, Duration.between(refTime.toInstant(), now).toSeconds());
                    double decay = Math.exp(-ageSeconds / 5184000.0);
                    double salience = memory.salience() == null ? 0.7 : memory.salience().doubleValue();
                    double combined = (lexical * 0.65 + decay * 0.20 + (sameBook ? 0.15 : 0.0)) * salience;
                    return new Scored(memory, combined);
                })
                .filter(item -> item.score() > 0.0)
                .sorted(Comparator.comparingDouble(Scored::score).reversed())
                .limit(bounded)
                .map(Scored::memory)
                .toList();
    }

    public boolean suppressed(long userId, String content) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT FROM reader_memories WHERE user_id=? AND status IN ('DISABLED','FORGOTTEN')
                    AND lower(btrim(content))=lower(btrim(?)))
                """, Boolean.class, userId, content));
    }

    @Transactional
    public Long reconcile(long userId, MemoryType type, String original, String content, Long sessionId,
                          List<Long> books, String vector, double salience, Long target) {
        lock(userId);
        if (suppressed(userId, original)) return null;
        if (target != null && !Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT FROM reader_memories WHERE user_id=? AND id=? AND status='ACTIVE'
                    AND valid_until IS NULL)
                """, Boolean.class, userId, target))) return null;
        Long id = insert(userId, type, content, sessionId, books, vector, salience);
        if (id != null && target != null) supersede(userId, target, id);
        return id;
    }

    @Transactional
    public Long insert(
            long userId,
            MemoryType type,
            String content,
            Long sourceSessionId,
            List<Long> bookIds,
            String embeddingLiteral,
            double salience) {
        lock(userId);
        Long duplicate = jdbc.queryForObject("""
                SELECT COUNT(*) FROM reader_memories
                WHERE user_id = ? AND (status IN ('DISABLED','FORGOTTEN') OR valid_until IS NULL)
                  AND lower(btrim(content)) = lower(btrim(?))
                """, Long.class, userId, content);
        if (duplicate != null && duplicate > 0) {
            return null;
        }
        BigDecimal clampedSalience = BigDecimal.valueOf(Math.max(0.0, Math.min(1.0, salience)))
                .setScale(3, RoundingMode.HALF_UP);
        Long[] booksArray = bookIds == null ? new Long[0]
                : bookIds.stream().filter(id -> id != null && id > 0).distinct().toArray(Long[]::new);
        return jdbc.queryForObject("""
                INSERT INTO reader_memories (
                    user_id, memory_type, content, source_session_id, book_ids, embedding, salience, status
                ) VALUES (?, ?, ?, ?, ?, CAST(? AS vector), ?, 'ACTIVE')
                RETURNING id
                """, Long.class, userId, type.name(), content.trim(), sourceSessionId,
                booksArray, embeddingLiteral, clampedSalience);
    }

    /**
     * Non-destructive Zep-style temporal supersession: marks the old memory with {@code valid_until}
     * and {@code superseded_by} so evolution history is preserved while active recall sees only the latest version.
     */
    public boolean supersede(long userId, long oldMemoryId, long newMemoryId) {
        int updated = jdbc.update("""
                UPDATE reader_memories
                SET valid_until = CURRENT_TIMESTAMP,
                    superseded_by = ?,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = ? AND user_id = ? AND status = 'ACTIVE' AND valid_until IS NULL
                """, newMemoryId, oldMemoryId, userId);
        return updated > 0;
    }

    @Transactional
    public boolean forget(long userId, long memoryId) {
        lock(userId);
        return markForgotten(userId, memoryId, false);
    }

    public boolean markForgotten(long userId, long memoryId, boolean includeDisabled) {
        int updated = jdbc.update("""
                UPDATE reader_memories
                SET status = 'FORGOTTEN',
                    valid_until = COALESCE(valid_until, CURRENT_TIMESTAMP),
                    updated_at = now()
                WHERE id = ? AND user_id = ? AND (status='ACTIVE' OR (? AND status='DISABLED')) AND valid_until IS NULL
                """, memoryId, userId, includeDisabled);
        return updated > 0;
    }

    public Optional<SessionSummary> findSessionSummary(long userId, long sessionId) {
        List<SessionSummary> rows = jdbc.query("""
                SELECT rolling_summary, summary_through_message_id
                FROM chat_sessions
                WHERE id = ? AND user_id = ?
                """, (rs, i) -> new SessionSummary(
                rs.getString("rolling_summary"),
                rs.getObject("summary_through_message_id") == null ? null : rs.getLong("summary_through_message_id")),
                sessionId, userId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public List<IndexedHistoryMessage> findOverflowMessages(
            long userId, long sessionId, int keepRecentCount, Long afterMessageId) {
        List<IndexedHistoryMessage> all = jdbc.query("""
                SELECT id, role, content
                FROM chat_messages
                WHERE user_id = ? AND session_id = ? AND status = 'COMPLETED'
                ORDER BY id ASC
                """, (rs, i) -> new IndexedHistoryMessage(
                rs.getLong("id"), rs.getString("role"), rs.getString("content")),
                userId, sessionId);
        int cutoffIndex = all.size() - keepRecentCount;
        if (cutoffIndex <= 0) {
            return List.of();
        }
        return all.subList(0, cutoffIndex).stream()
                .filter(msg -> afterMessageId == null || msg.id() > afterMessageId)
                .toList();
    }

    public void saveSessionSummary(long userId, long sessionId, String summary, long throughMessageId) {
        jdbc.update("""
                UPDATE chat_sessions
                SET rolling_summary = ?, summary_through_message_id = ?, updated_at = now()
                WHERE id = ? AND user_id = ?
                  AND (summary_through_message_id IS NULL OR summary_through_message_id < ?)
                """, summary, throughMessageId, sessionId, userId, throughMessageId);
    }

    private ReaderMemoryVO mapMemory(java.sql.ResultSet rs) throws SQLException {
        return mapMemory(rs, false);
    }

    private ReaderMemoryVO mapMemory(java.sql.ResultSet rs, boolean disabled) throws SQLException {
        Array sqlArray = rs.getArray("book_ids");
        List<Long> bookIds = List.of();
        if (sqlArray != null) {
            Object raw = sqlArray.getArray();
            if (raw instanceof Long[] longs) {
                bookIds = Arrays.asList(longs);
            }
        }
        return new ReaderMemoryVO(
                rs.getLong("id"),
                MemoryType.valueOf(rs.getString("memory_type")),
                rs.getString("content"),
                rs.getObject("source_session_id") == null ? null : rs.getLong("source_session_id"),
                bookIds,
                rs.getBigDecimal("salience"),
                rs.getObject("last_accessed_at", OffsetDateTime.class),
                rs.getObject("created_at", OffsetDateTime.class), disabled);
    }
}
