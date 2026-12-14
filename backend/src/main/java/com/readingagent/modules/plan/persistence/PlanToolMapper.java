package com.readingagent.modules.plan.persistence;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PlanToolMapper {

    @Select("""
            SELECT version FROM reader_profiles WHERE user_id = #{userId}
            """)
    Long profileVersion(@Param("userId") Long userId);

    @Select("""
            SELECT COUNT(*) FROM profile_facets
            WHERE user_id = #{userId} AND status = 'ACTIVE'
            """)
    long activeProfileFacetCount(@Param("userId") Long userId);

    @Select("""
            SELECT id, facet_type, facet_value, stance, origin, confidence, statement, updated_at
            FROM profile_facets
            WHERE user_id = #{userId} AND status = 'ACTIVE'
            ORDER BY CASE origin WHEN 'EXPLICIT' THEN 0 ELSE 1 END,
                     confidence DESC NULLS LAST, updated_at DESC, id DESC
            LIMIT #{limit}
            """)
    List<ProfileFacetRow> activeProfileFacets(
            @Param("userId") Long userId, @Param("limit") int limit);

    @Select("""
            SELECT COUNT(*) AS total_sessions,
                   COUNT(DISTINCT read_date) AS active_days,
                   COALESCE(SUM(duration_seconds), 0) AS total_seconds,
                   COALESCE(AVG(duration_seconds), 0) AS average_session_seconds
            FROM reading_sessions
            WHERE user_id = #{userId} AND read_date BETWEEN #{startDate} AND #{endDate}
            """)
    BehaviorTotalsRow behaviorTotals(
            @Param("userId") Long userId,
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate);

    @Select("""
            SELECT EXTRACT(HOUR FROM local_started_at)::int AS hour
            FROM reading_sessions
            WHERE user_id = #{userId}
              AND read_date BETWEEN #{startDate} AND #{endDate}
              AND local_started_at IS NOT NULL
            GROUP BY EXTRACT(HOUR FROM local_started_at)
            ORDER BY SUM(duration_seconds) DESC, hour ASC
            LIMIT 1
            """)
    PreferredHourRow preferredHour(
            @Param("userId") Long userId,
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate);

    @Select("""
            <script>
            SELECT b.id, b.title, b.reading_status,
                   rp.progress_percent, rp.spine_index, pj.status AS parse_status
            FROM books b
            LEFT JOIN reading_progress rp
              ON rp.book_id = b.id AND rp.user_id = b.user_id
            LEFT JOIN parse_jobs pj
              ON pj.book_id = b.id AND pj.user_id = b.user_id
            WHERE b.user_id = #{userId}
            <if test="selected != null">
              AND (b.reading_status = 'READING'
                <if test="!selected.isEmpty()">
                  OR (b.reading_status = 'UNREAD' AND b.id IN
                    <foreach collection="selected" item="id" open="(" separator="," close=")">#{id}</foreach>)
                </if>
              )
            </if>
            ORDER BY CASE b.reading_status
                         WHEN 'READING' THEN 0
                         WHEN 'UNREAD' THEN 1
                         ELSE 2
                     END,
                     b.updated_at DESC, b.id DESC
            LIMIT #{limit}
            </script>
            """)
    List<BookOutlineRow> bookOutlines(
            @Param("userId") Long userId, @Param("limit") int limit,
            @Param("selected") List<Long> selected);

    @Select("""
            <script>
            WITH chapters AS (
                SELECT c.book_id,
                       CAST(c.anchor_json ->> 'spineIndex' AS integer) AS spine_index,
                       COALESCE(MAX(c.chapter_title), 'Unnamed chapter') AS chapter_title,
                       MIN(c.chunk_index) AS start_chunk_index,
                       MAX(c.chunk_index) AS end_chunk_index,
                       SUM(char_length(c.content))::bigint AS approx_characters,
                       MAX(rp.spine_index) AS current_spine_index
                FROM book_chunks c
                JOIN parse_jobs j
                  ON j.book_id = c.book_id AND j.user_id = c.user_id
                 AND j.status = 'READY'
                 AND j.embedding_model = c.embedding_model
                LEFT JOIN reading_progress rp
                  ON rp.book_id = c.book_id AND rp.user_id = c.user_id
                WHERE c.user_id = #{userId}
                  AND c.book_id IN
                  <foreach collection="bookIds" item="bookId" open="(" separator="," close=")">
                    #{bookId}
                  </foreach>
                GROUP BY c.book_id, c.anchor_json ->> 'spineIndex'
            ), ranked AS (
                SELECT chapters.*,
                       ROW_NUMBER() OVER (
                           PARTITION BY book_id
                           ORDER BY CASE
                                        WHEN spine_index >= COALESCE(current_spine_index, 1) THEN 0
                                        ELSE 1
                                    END,
                                    CASE
                                        WHEN spine_index >= COALESCE(current_spine_index, 1)
                                            THEN spine_index
                                        ELSE -spine_index
                                    END
                       ) AS chapter_position,
                       COUNT(*) OVER (PARTITION BY book_id) AS total_chapters
                FROM chapters
            )
            SELECT book_id, spine_index, chapter_title, start_chunk_index, end_chunk_index,
                   approx_characters, total_chapters
            FROM ranked
            WHERE chapter_position &lt;= #{limitPerBook}
            ORDER BY book_id, chapter_position
            </script>
            """)
    List<ChapterOutlineRow> chapterOutlines(
            @Param("userId") Long userId,
            @Param("bookIds") List<Long> bookIds,
            @Param("limitPerBook") int limitPerBook);

    @Select("""
            SELECT i.scheduled_date, i.book_id, b.title, SUM(i.planned_minutes)::bigint AS planned_minutes
            FROM reading_plan_items i
            LEFT JOIN books b ON b.id = i.book_id AND b.user_id = i.user_id
            WHERE i.user_id = #{userId} AND i.plan_id = #{planId}
              AND i.scheduled_date BETWEEN #{startDate} AND #{endDate}
            GROUP BY i.scheduled_date, i.book_id, b.title
            ORDER BY i.scheduled_date, i.book_id
            """)
    List<PlannedAdherenceRow> plannedAdherence(
            @Param("userId") Long userId,
            @Param("planId") long planId,
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate);

    @Select("""
            SELECT s.read_date, s.book_id, b.title, SUM(s.duration_seconds)::bigint AS actual_seconds
            FROM reading_sessions s
            JOIN books b ON b.id = s.book_id AND b.user_id = s.user_id
            WHERE s.user_id = #{userId}
              AND s.read_date BETWEEN #{startDate} AND #{endDate}
            GROUP BY s.read_date, s.book_id, b.title
            ORDER BY s.read_date, s.book_id
            """)
    List<ActualAdherenceRow> actualAdherence(
            @Param("userId") Long userId,
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate);

    @Select("""
            <script>
            SELECT book_id, chunk_index, anchor_json ->> 'spineIndex' AS spine_index
            FROM book_chunks
            WHERE user_id = #{userId}
              AND (
                <foreach collection="coordinates" item="c" separator=" OR ">
                    (book_id = #{c.bookId} AND chunk_index = #{c.chunkIndex})
                </foreach>
              )
            </script>
            """)
    List<ChunkCoordinateRow> chunks(
            @Param("userId") Long userId,
            @Param("coordinates") List<ChunkCoordinate> coordinates);

    record ProfileFacetRow(
            Long id,
            String type,
            String value,
            String stance,
            String origin,
            BigDecimal confidence,
            String statement,
            OffsetDateTime updatedAt) {
    }

    record BehaviorTotalsRow(
            Long totalSessions,
            Integer activeDays,
            Long totalSeconds,
            Double averageSessionSeconds) {
    }

    record PreferredHourRow(Integer hour) {
    }

    record BookOutlineRow(
            Long bookId,
            String title,
            String readingStatus,
            BigDecimal progressPercent,
            Integer spineIndex,
            String parseStatus) {
    }

    record ChapterOutlineRow(
            Long bookId,
            Integer spineIndex,
            String chapterTitle,
            Integer startChunkIndex,
            Integer endChunkIndex,
            Long approxCharacters,
            Integer totalChapters) {
    }

    record PlannedAdherenceRow(
            LocalDate date,
            Long bookId,
            String bookTitle,
            Long plannedMinutes) {
    }

    record ActualAdherenceRow(
            LocalDate date,
            Long bookId,
            String bookTitle,
            Long actualSeconds) {
    }

    record ChunkCoordinate(long bookId, int chunkIndex) {
    }

    record ChunkCoordinateRow(long bookId, int chunkIndex, int spineIndex) {
    }
}
