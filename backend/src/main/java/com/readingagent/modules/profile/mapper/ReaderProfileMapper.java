package com.readingagent.modules.profile.mapper;

import com.readingagent.modules.profile.model.entity.ReaderProfile;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import java.time.OffsetDateTime;
import java.util.UUID;

@Mapper
public interface ReaderProfileMapper {

    @Insert("""
            INSERT INTO reader_profiles (user_id)
            VALUES (#{userId})
            ON CONFLICT (user_id) DO NOTHING
            """)
    int insertIfAbsent(@Param("userId") Long userId);

    @Select("""
            SELECT user_id, version, last_refresh_request_id, refreshing_since, created_at, updated_at
            FROM reader_profiles
            WHERE user_id = #{userId}
            """)
    ReaderProfile find(@Param("userId") Long userId);

    @Select("""
            SELECT user_id, version, last_refresh_request_id, refreshing_since, created_at, updated_at
            FROM reader_profiles
            WHERE user_id = #{userId}
            FOR UPDATE
            """)
    ReaderProfile lock(@Param("userId") Long userId);

    @Select("""
            UPDATE reader_profiles
            SET version = version + 1, updated_at = CURRENT_TIMESTAMP
            WHERE user_id = #{userId}
            RETURNING version
            """)
    Long incrementVersion(@Param("userId") Long userId);

    @Select("""
            UPDATE reader_profiles
            SET last_refresh_request_id = #{requestId},
                refreshing_since = #{now},
                updated_at = #{now}
            WHERE user_id = #{userId}
              AND (refreshing_since IS NULL OR refreshing_since <= #{staleBefore})
            RETURNING version
            """)
    Long claimRefresh(
            @Param("userId") Long userId,
            @Param("requestId") UUID requestId,
            @Param("now") OffsetDateTime now,
            @Param("staleBefore") OffsetDateTime staleBefore);

    @Select("""
            UPDATE reader_profiles
            SET version = version + 1,
                refreshing_since = NULL,
                updated_at = CURRENT_TIMESTAMP
            WHERE user_id = #{userId}
              AND last_refresh_request_id = #{requestId}
              AND refreshing_since IS NOT NULL
            RETURNING version
            """)
    Long completeRefresh(
            @Param("userId") Long userId,
            @Param("requestId") UUID requestId);

    @Update("""
            UPDATE reader_profiles
            SET last_refresh_request_id = NULL, refreshing_since = NULL,
                updated_at = CURRENT_TIMESTAMP
            WHERE user_id = #{userId} AND last_refresh_request_id = #{requestId}
              AND refreshing_since IS NOT NULL
            """)
    int releaseRefresh(
            @Param("userId") Long userId,
            @Param("requestId") UUID requestId);
}
