package com.readingagent.modules.reading.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.readingagent.modules.reading.model.entity.ReadingProgress;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ReadingProgressMapper extends BaseMapper<ReadingProgress> {

    @Select("""
            INSERT INTO reading_progress (
                user_id, book_id, cfi, progress_percent, client_updated_at, created_at, updated_at
            ) VALUES (
                #{userId}, #{bookId}, #{cfi}, #{progressPercent}, #{clientUpdatedAt},
                CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
            )
            ON CONFLICT (user_id, book_id) DO UPDATE
            SET cfi = EXCLUDED.cfi,
                progress_percent = EXCLUDED.progress_percent,
                client_updated_at = EXCLUDED.client_updated_at,
                updated_at = CURRENT_TIMESTAMP
            WHERE reading_progress.client_updated_at <= EXCLUDED.client_updated_at
            RETURNING id, user_id, book_id, cfi, progress_percent, client_updated_at, created_at, updated_at
            """)
    ReadingProgress upsert(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId,
            @Param("cfi") String cfi,
            @Param("progressPercent") BigDecimal progressPercent,
            @Param("clientUpdatedAt") OffsetDateTime clientUpdatedAt);

    @Select("""
            SELECT id, user_id, book_id, cfi, progress_percent, client_updated_at, created_at, updated_at
            FROM reading_progress
            WHERE user_id = #{userId} AND book_id = #{bookId}
            """)
    ReadingProgress selectOwned(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId);
}
