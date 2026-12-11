package com.readingagent.modules.retrieval.digest;

import com.readingagent.modules.pipeline.parser.SectionRole;
import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * PostgreSQL persistence adapter for {@code book_chapter_digests}.
 */
@Repository
public class ChapterDigestRepository {
    private final JdbcTemplate jdbc;

    public ChapterDigestRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<ChapterDigestVO> findByBookUpToSpine(long userId, long bookId, Integer maxSpineIndex) {
        if (maxSpineIndex == null) {
            return jdbc.query("""
                    SELECT book_id, spine_index, chapter_title, section_role, content_hash,
                           summary, key_entities, char_count
                    FROM book_chapter_digests
                    WHERE user_id = ? AND book_id = ?
                    ORDER BY spine_index ASC
                    """, this::mapRow, userId, bookId);
        }
        return jdbc.query("""
                SELECT book_id, spine_index, chapter_title, section_role, content_hash,
                       summary, key_entities, char_count
                FROM book_chapter_digests
                WHERE user_id = ? AND book_id = ? AND spine_index <= ?
                ORDER BY spine_index ASC
                """, this::mapRow, userId, bookId, maxSpineIndex);
    }

    public void upsertAll(long userId, long bookId, List<ChapterDigestVO> digests) {
        if (digests == null || digests.isEmpty()) {
            return;
        }
        String sql = """
                INSERT INTO book_chapter_digests (
                    user_id, book_id, spine_index, chapter_title, section_role,
                    content_hash, summary, key_entities, char_count
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id, book_id, spine_index) DO UPDATE SET
                    chapter_title = EXCLUDED.chapter_title,
                    section_role = EXCLUDED.section_role,
                    content_hash = EXCLUDED.content_hash,
                    summary = EXCLUDED.summary,
                    key_entities = EXCLUDED.key_entities,
                    char_count = EXCLUDED.char_count,
                    updated_at = CURRENT_TIMESTAMP
                """;
        for (ChapterDigestVO digest : digests) {
            jdbc.update(connection -> {
                var ps = connection.prepareStatement(sql);
                ps.setLong(1, userId);
                ps.setLong(2, bookId);
                ps.setInt(3, digest.spineIndex());
                ps.setString(4, truncateTitle(digest.chapterTitle()));
                ps.setString(5, digest.sectionRole().name());
                ps.setString(6, digest.contentHash());
                ps.setString(7, digest.summary());
                String[] entities = digest.keyEntities() == null
                        ? new String[0]
                        : digest.keyEntities().toArray(String[]::new);
                Array array = connection.createArrayOf("text", entities);
                ps.setArray(8, array);
                ps.setInt(9, Math.max(0, digest.charCount()));
                return ps;
            });
        }
    }

    public int deleteByBook(long userId, long bookId) {
        return jdbc.update("DELETE FROM book_chapter_digests WHERE user_id = ? AND book_id = ?", userId, bookId);
    }

    private ChapterDigestVO mapRow(java.sql.ResultSet rs, int rowNum) throws SQLException {
        List<String> entities = List.of();
        Array sqlArray = rs.getArray("key_entities");
        if (sqlArray != null) {
            Object raw = sqlArray.getArray();
            if (raw instanceof Object[] items && items.length > 0) {
                List<String> list = new ArrayList<>(items.length);
                for (Object item : items) {
                    if (item != null) {
                        list.add(item.toString());
                    }
                }
                entities = List.copyOf(list);
            }
        }
        return new ChapterDigestVO(
                rs.getLong("book_id"),
                rs.getInt("spine_index"),
                rs.getString("chapter_title"),
                parseRole(rs.getString("section_role")),
                rs.getString("content_hash").trim(),
                rs.getString("summary"),
                entities,
                rs.getInt("char_count"));
    }

    private static SectionRole parseRole(String value) {
        if (value == null || value.isBlank()) {
            return SectionRole.BODY;
        }
        try {
            return SectionRole.valueOf(value);
        } catch (IllegalArgumentException exception) {
            return SectionRole.BODY;
        }
    }

    private static String truncateTitle(String title) {
        if (title == null) {
            return null;
        }
        return title.length() <= 255 ? title : title.substring(0, 255);
    }
}
