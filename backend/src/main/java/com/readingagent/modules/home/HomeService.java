package com.readingagent.modules.home;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HomeService {
    static final int CONTINUE_LIMIT = 3;
    static final int NOTE_LIMIT = 3;
    static final int CONCEPT_LIMIT = 8;
    private static final int STREAK_WINDOW_DAYS = 366;

    private final NamedParameterJdbcTemplate jdbc;

    public HomeService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public HomeVO home(ZoneId zone) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        LocalDate today = LocalDate.now(zone);
        var params = new MapSqlParameterSource("userId", userId)
                .addValue("today", today)
                .addValue("weekStart", today.minusDays(6))
                .addValue("streakStart", today.minusDays(STREAK_WINDOW_DAYS))
                .addValue("linkSince", OffsetDateTime.now().minusDays(7));
        var reading = continueReading(params);
        var counts = counts(params);
        return new HomeVO(reading, rhythm(params, today), counts, recentNotes(params),
                latestReflection(params), topConcepts(params), jdbc.queryForObject("""
                        SELECT COUNT(*) FROM knowledge_links
                        WHERE user_id = :userId AND removed_at IS NULL AND created_at >= :linkSince
                        """, params, Long.class),
                reading.isEmpty() && counts.books() > 0 ? lastFinished(params) : null,
                counts.links() > 0 ? latestPair(params) : null);
    }

    private HomeVO.FinishedBook lastFinished(MapSqlParameterSource params) {
        return jdbc.query("""
                SELECT id, title FROM books WHERE user_id = :userId AND reading_status = 'FINISHED'
                ORDER BY updated_at DESC, id DESC LIMIT 1
                """, params, (rs, i) -> new HomeVO.FinishedBook(rs.getLong("id"), rs.getString("title")))
                .stream().findFirst().orElse(null);
    }

    private HomeVO.BookPair latestPair(MapSqlParameterSource params) {
        return jdbc.query("""
                SELECT a.title AS source, b.title AS target FROM knowledge_links l
                JOIN books a ON a.id = l.source_book_id AND a.user_id = l.user_id
                JOIN books b ON b.id = l.target_book_id AND b.user_id = l.user_id
                WHERE l.user_id = :userId AND l.removed_at IS NULL AND a.id <> b.id
                ORDER BY l.created_at DESC, l.id DESC LIMIT 1
                """, params, (rs, i) -> new HomeVO.BookPair(rs.getString("source"), rs.getString("target")))
                .stream().findFirst().orElse(null);
    }

    /** Books in progress, most recently read first; topped up with the newest unopened books. */
    private List<HomeVO.ContinueBook> continueReading(MapSqlParameterSource params) {
        return jdbc.query("""
                WITH activity AS (
                    SELECT book_id, MAX(started_at + duration_seconds * interval '1 second') AS last_session
                    FROM reading_sessions WHERE user_id = :userId GROUP BY book_id
                ), desk AS (
                    SELECT b.id, b.title, b.author, b.created_at, b.reading_status, rp.progress_percent, rp.spine_index,
                           GREATEST(rp.client_updated_at, a.last_session) AS last_read
                    FROM books b
                    LEFT JOIN reading_progress rp ON rp.book_id = b.id AND rp.user_id = b.user_id
                    LEFT JOIN activity a ON a.book_id = b.id
                    WHERE b.user_id = :userId AND b.reading_status <> 'FINISHED'
                    ORDER BY last_read DESC NULLS LAST, b.created_at DESC, b.id DESC
                    LIMIT %d
                )
                SELECT d.*, j.status AS parse_status,
                       (SELECT c.chapter_title FROM book_chunks c
                        WHERE c.user_id = :userId AND c.book_id = d.id AND c.embedding_model = j.embedding_model
                          AND j.status = 'READY' AND c.anchor_json ->> 'spineIndex' = d.spine_index::text
                        ORDER BY c.chunk_index LIMIT 1) AS chapter_title
                FROM desk d
                LEFT JOIN parse_jobs j ON j.user_id = :userId AND j.book_id = d.id
                ORDER BY d.last_read DESC NULLS LAST, d.created_at DESC, d.id DESC
                """.formatted(CONTINUE_LIMIT), params, (rs, i) -> new HomeVO.ContinueBook(
                rs.getLong("id"), rs.getString("title"), rs.getString("author"), rs.getString("reading_status"),
                rs.getBigDecimal("progress_percent"), rs.getObject("last_read", OffsetDateTime.class),
                rs.getObject("spine_index", Integer.class), rs.getString("chapter_title"), rs.getString("parse_status")));
    }

    private HomeVO.Rhythm rhythm(MapSqlParameterSource params, LocalDate today) {
        record Day(LocalDate date, long seconds) {
        }
        List<Day> days = jdbc.query("""
                SELECT read_date, SUM(duration_seconds) AS seconds
                FROM reading_sessions
                WHERE user_id = :userId AND read_date BETWEEN :streakStart AND :today
                GROUP BY read_date
                HAVING SUM(duration_seconds) > 0
                """, params, (rs, i) -> new Day(rs.getObject("read_date", LocalDate.class), rs.getLong("seconds")));
        Set<LocalDate> active = new HashSet<>();
        long todaySeconds = 0;
        long weekSeconds = 0;
        int activeThisWeek = 0;
        LocalDate weekStart = today.minusDays(6);
        for (Day day : days) {
            active.add(day.date());
            if (day.date().equals(today)) todaySeconds = day.seconds();
            if (!day.date().isBefore(weekStart)) {
                weekSeconds += day.seconds();
                activeThisWeek++;
            }
        }
        // A streak survives until the end of today: yesterday's run still counts before today's reading.
        LocalDate cursor = active.contains(today) ? today : today.minusDays(1);
        int streak = 0;
        while (active.contains(cursor)) {
            streak++;
            cursor = cursor.minusDays(1);
        }
        return new HomeVO.Rhythm(todaySeconds, weekSeconds, activeThisWeek, streak);
    }

    private HomeVO.Counts counts(MapSqlParameterSource params) {
        return jdbc.queryForObject("""
                SELECT (SELECT COUNT(*) FROM books WHERE user_id = :userId) AS books,
                       (SELECT COUNT(*) FROM reading_notes WHERE user_id = :userId) AS notes,
                       (SELECT COUNT(*) FROM reading_reflections WHERE user_id = :userId) AS reflections,
                       (SELECT COUNT(*) FROM knowledge_concepts WHERE user_id = :userId) AS concepts,
                       (SELECT COUNT(*) FROM knowledge_links WHERE user_id = :userId AND removed_at IS NULL) AS links
                """, params, (rs, i) -> new HomeVO.Counts(rs.getLong("books"), rs.getLong("notes"),
                rs.getLong("reflections"), rs.getLong("concepts"), rs.getLong("links")));
    }

    private List<HomeVO.RecentNote> recentNotes(MapSqlParameterSource params) {
        return jdbc.query("""
                SELECT n.id, n.book_id, b.title, n.chapter_title, n.quote, n.content, n.cfi, n.color, n.created_at
                FROM reading_notes n JOIN books b ON b.id = n.book_id AND b.user_id = n.user_id
                WHERE n.user_id = :userId
                ORDER BY n.created_at DESC, n.id DESC
                LIMIT %d
                """.formatted(NOTE_LIMIT), params, (rs, i) -> new HomeVO.RecentNote(
                rs.getLong("id"), rs.getLong("book_id"), rs.getString("title"), rs.getString("chapter_title"),
                rs.getString("quote"), rs.getString("content"), rs.getString("cfi"), rs.getString("color"),
                rs.getObject("created_at", OffsetDateTime.class)));
    }

    private HomeVO.RecentReflection latestReflection(MapSqlParameterSource params) {
        return jdbc.query("""
                SELECT r.id, r.book_id, b.title, r.spine_index, r.chapter_title, r.content, r.created_at
                FROM reading_reflections r JOIN books b ON b.id = r.book_id AND b.user_id = r.user_id
                WHERE r.user_id = :userId
                ORDER BY r.created_at DESC, r.id DESC
                LIMIT 1
                """, params, (rs, i) -> new HomeVO.RecentReflection(
                rs.getLong("id"), rs.getLong("book_id"), rs.getString("title"),
                rs.getObject("spine_index") == null ? null : rs.getInt("spine_index"),
                rs.getString("chapter_title"), rs.getString("content"),
                rs.getObject("created_at", OffsetDateTime.class))).stream().findFirst().orElse(null);
    }

    private List<HomeVO.ConceptGlance> topConcepts(MapSqlParameterSource params) {
        return jdbc.query("""
                SELECT c.id, c.name, COUNT(DISTINCT s.book_id) AS books, COUNT(*) AS mentions
                FROM knowledge_concepts c
                JOIN knowledge_mentions m ON m.concept_id = c.id
                JOIN knowledge_sources s ON s.id = m.source_id
                WHERE c.user_id = :userId
                GROUP BY c.id, c.name
                ORDER BY books DESC, mentions DESC, c.id
                LIMIT %d
                """.formatted(CONCEPT_LIMIT), params, (rs, i) -> new HomeVO.ConceptGlance(
                rs.getLong("id"), rs.getString("name"), rs.getInt("books"), rs.getInt("mentions")));
    }
}
