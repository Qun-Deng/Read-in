package com.readingagent.modules.reading.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.readingagent.modules.reading.model.entity.ReadingProgress;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ReadingProgressMapper extends BaseMapper<ReadingProgress> {

    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    @Select(value = """
            INSERT INTO reading_progress AS rp (
                user_id, book_id, cfi, progress_percent, spine_index,
                client_updated_at, created_at, updated_at
            ) VALUES (
                #{userId}, #{bookId}, #{cfi}, #{progressPercent}, #{spineIndex}, #{clientUpdatedAt},
                CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
            )
            ON CONFLICT (user_id, book_id) DO UPDATE
            SET cfi = EXCLUDED.cfi,
                progress_percent = EXCLUDED.progress_percent,
                -- An older client can only reuse the known spine at the same CFI.
                spine_index = CASE WHEN rp.cfi = EXCLUDED.cfi
                    THEN COALESCE(EXCLUDED.spine_index, rp.spine_index)
                    ELSE EXCLUDED.spine_index END,
                client_updated_at = EXCLUDED.client_updated_at,
                updated_at = CURRENT_TIMESTAMP
            WHERE rp.client_updated_at <= EXCLUDED.client_updated_at
              AND (rp.client_updated_at, rp.cfi, rp.progress_percent, rp.spine_index)
                  IS DISTINCT FROM (EXCLUDED.client_updated_at, EXCLUDED.cfi,
                      EXCLUDED.progress_percent, COALESCE(EXCLUDED.spine_index, rp.spine_index))
            RETURNING id, user_id, book_id, cfi, progress_percent, spine_index,
                      client_updated_at, created_at, updated_at
            """, affectData = true)
    ReadingProgress upsert(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId,
            @Param("cfi") String cfi,
            @Param("progressPercent") BigDecimal progressPercent,
            @Param("spineIndex") Integer spineIndex,
            @Param("clientUpdatedAt") OffsetDateTime clientUpdatedAt);

    @Select("""
            SELECT id, user_id, book_id, cfi, progress_percent, spine_index,
                   client_updated_at, created_at, updated_at
            FROM reading_progress
            WHERE user_id = #{userId} AND book_id = #{bookId}
            """)
    ReadingProgress selectOwned(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId);
}
