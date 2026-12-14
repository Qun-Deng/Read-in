package com.readingagent.modules.reading.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.readingagent.modules.reading.model.entity.ReadingSession;
import com.readingagent.modules.reading.model.vo.DailyReadingVO;
import com.readingagent.modules.reading.model.vo.ReadingTotalsVO;
import com.readingagent.modules.reading.model.vo.ReadingStatsVO;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ReadingSessionMapper extends BaseMapper<ReadingSession> {

    @Select("""
            SELECT max(started_at + duration_seconds * interval '1 second')
            FROM reading_sessions WHERE user_id = #{userId} AND book_id = #{bookId}
            """)
    OffsetDateTime lastReadAt(@Param("userId") Long userId, @Param("bookId") Long bookId);

    @Select("""
            INSERT INTO reading_sessions (
                user_id, book_id, client_session_id, started_at, read_date,
                local_started_at, duration_seconds
            ) VALUES (
                #{userId}, #{bookId}, #{clientSessionId}, #{startedAt}, #{readDate},
                #{localStartedAt}, #{durationSeconds}
            )
            ON CONFLICT (user_id, client_session_id) DO NOTHING
            RETURNING id, user_id, book_id, client_session_id, started_at, read_date,
                      local_started_at, duration_seconds, created_at
            """)
    Long insertIdempotent(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId,
            @Param("clientSessionId") UUID clientSessionId,
            @Param("startedAt") OffsetDateTime startedAt,
            @Param("readDate") LocalDate readDate,
            @Param("localStartedAt") LocalDateTime localStartedAt,
            @Param("durationSeconds") Integer durationSeconds);

    @Select("""
            SELECT id, user_id, book_id, client_session_id, started_at, read_date,
                   local_started_at, duration_seconds, created_at
            FROM reading_sessions
            WHERE user_id = #{userId} AND client_session_id = #{clientSessionId}
            """)
    ReadingSession selectByClientSession(
            @Param("userId") Long userId,
            @Param("clientSessionId") UUID clientSessionId);

    @Select("""
            SELECT
                COALESCE(SUM(duration_seconds), 0) AS total_seconds,
                COALESCE(SUM(CASE WHEN read_date = #{today} THEN duration_seconds ELSE 0 END), 0)
                    AS today_seconds,
                COUNT(*) AS total_sessions
            FROM reading_sessions
            WHERE user_id = #{userId}
            """)
    ReadingStatsVO selectSummary(
            @Param("userId") Long userId,
            @Param("today") LocalDate today);

    @Select("""
            SELECT read_date AS date, SUM(duration_seconds) AS total_seconds
            FROM reading_sessions
            WHERE user_id = #{userId}
              AND read_date BETWEEN #{startDate} AND #{endDate}
            GROUP BY read_date
            ORDER BY read_date ASC
            """)
    List<DailyReadingVO> selectDailyTotals(
            @Param("userId") Long userId,
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate);

    @Select("""
            SELECT COALESCE(SUM(duration_seconds), 0) AS seconds, COUNT(*) AS sessions,
                   COUNT(DISTINCT read_date) AS active_days, COUNT(DISTINCT book_id) AS books
            FROM reading_sessions
            WHERE user_id = #{userId} AND read_date <= #{end}
              AND (CAST(#{start} AS date) IS NULL OR read_date >= #{start})
            """)
    ReadingTotalsVO selectTotals(@Param("userId") Long userId, @Param("start") LocalDate start,
                                 @Param("end") LocalDate end);

    record PatternRow(LocalDate date, Long bookId, String title, Integer hour, Long seconds, Long sessions) {}

    @Select("""
            SELECT s.read_date, s.book_id, b.title, EXTRACT(HOUR FROM s.local_started_at)::int AS local_hour,
                   SUM(s.duration_seconds) AS seconds, COUNT(*) AS sessions
            FROM reading_sessions s
            JOIN books b ON b.id = s.book_id AND b.user_id = s.user_id
            WHERE s.user_id = #{userId} AND s.read_date BETWEEN #{startDate} AND #{endDate}
            GROUP BY s.read_date, s.book_id, b.title, local_hour
            """)
    List<PatternRow> selectPatterns(
            @Param("userId") Long userId,
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate);
}
