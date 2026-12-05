package com.readingagent.modules.reading.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.readingagent.modules.reading.model.entity.ReadingSession;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ReadingSessionMapper extends BaseMapper<ReadingSession> {

    @Select("""
            INSERT INTO reading_sessions (
                user_id, book_id, client_session_id, started_at, read_date, duration_seconds
            ) VALUES (
                #{userId}, #{bookId}, #{clientSessionId}, #{startedAt}, #{readDate}, #{durationSeconds}
            )
            ON CONFLICT (user_id, client_session_id) DO NOTHING
            RETURNING id, user_id, book_id, client_session_id, started_at, read_date, duration_seconds, created_at
            """)
    ReadingSession insertIdempotent(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId,
            @Param("clientSessionId") UUID clientSessionId,
            @Param("startedAt") OffsetDateTime startedAt,
            @Param("readDate") LocalDate readDate,
            @Param("durationSeconds") Integer durationSeconds);

    @Select("""
            SELECT id, user_id, book_id, client_session_id, started_at, read_date, duration_seconds, created_at
            FROM reading_sessions
            WHERE user_id = #{userId} AND client_session_id = #{clientSessionId}
            """)
    ReadingSession selectByClientSession(
            @Param("userId") Long userId,
            @Param("clientSessionId") UUID clientSessionId);
}
