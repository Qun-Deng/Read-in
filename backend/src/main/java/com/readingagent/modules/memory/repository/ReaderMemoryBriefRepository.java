package com.readingagent.modules.memory.repository;

import com.readingagent.modules.memory.model.ReaderMemoryBriefVO;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * PostgreSQL persistence adapter for {@code reader_memory_briefs} (V27).
 */
@Repository
public class ReaderMemoryBriefRepository {
    private final JdbcTemplate jdbc;

    public ReaderMemoryBriefRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<ReaderMemoryBriefVO> findByUser(long userId) {
        List<ReaderMemoryBriefVO> rows = jdbc.query("""
                SELECT version, content_md, token_count, user_edited_at, updated_at
                FROM reader_memory_briefs
                WHERE user_id = ?
                """, (rs, i) -> new ReaderMemoryBriefVO(
                rs.getLong("version"),
                rs.getString("content_md"),
                rs.getInt("token_count"),
                rs.getObject("user_edited_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class)), userId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    public ReaderMemoryBriefVO saveUserEdit(long userId, String contentMd, int tokenCount) {
        return jdbc.queryForObject("""
                INSERT INTO reader_memory_briefs (user_id, version, content_md, token_count, user_edited_at, updated_at, manual)
                VALUES (?, 1, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, true)
                ON CONFLICT (user_id) DO UPDATE SET
                    manual = true,
                    version = reader_memory_briefs.version + 1,
                    content_md = EXCLUDED.content_md,
                    token_count = EXCLUDED.token_count,
                    user_edited_at = CURRENT_TIMESTAMP,
                    updated_at = CURRENT_TIMESTAMP
                RETURNING version, content_md, token_count, user_edited_at, updated_at
                """, (rs, i) -> new ReaderMemoryBriefVO(
                rs.getLong("version"),
                rs.getString("content_md"),
                rs.getInt("token_count"),
                rs.getObject("user_edited_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class)), userId, contentMd, Math.max(0, tokenCount));
    }

    public ReaderMemoryBriefVO saveCompiled(long userId, String contentMd, int tokenCount) {
        return jdbc.queryForObject("""
                INSERT INTO reader_memory_briefs (user_id, version, content_md, token_count, updated_at)
                VALUES (?, 1, ?, ?, CURRENT_TIMESTAMP)
                ON CONFLICT (user_id) DO UPDATE SET
                    manual = false,
                    version = reader_memory_briefs.version + 1,
                    content_md = EXCLUDED.content_md,
                    token_count = EXCLUDED.token_count,
                    updated_at = CURRENT_TIMESTAMP
                RETURNING version, content_md, token_count, user_edited_at, updated_at
                """, (rs, i) -> new ReaderMemoryBriefVO(
                rs.getLong("version"),
                rs.getString("content_md"),
                rs.getInt("token_count"),
                rs.getObject("user_edited_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class)), userId, contentMd, Math.max(0, tokenCount));
    }
}
