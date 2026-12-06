package com.readingagent.modules.echo.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.readingagent.modules.echo.model.entity.CrossBookEcho;
import java.time.OffsetDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface CrossBookEchoMapper extends BaseMapper<CrossBookEcho> {

    @Update("""
            UPDATE cross_book_echoes
            SET status = 'SAVED', saved_at = #{savedAt}, updated_at = #{savedAt}
            WHERE id = #{echoId} AND user_id = #{userId} AND status = 'PENDING'
            """)
    int markSavedIfPending(
            @Param("echoId") Long echoId,
            @Param("userId") Long userId,
            @Param("savedAt") OffsetDateTime savedAt);

    @Update("""
            UPDATE cross_book_echoes
            SET status = 'IGNORED',
                ignored_at = #{ignoredAt},
                ignored_until = #{ignoredUntil},
                updated_at = #{ignoredAt}
            WHERE id = #{echoId} AND user_id = #{userId} AND status = 'PENDING'
            """)
    int markIgnoredIfPending(
            @Param("echoId") Long echoId,
            @Param("userId") Long userId,
            @Param("ignoredAt") OffsetDateTime ignoredAt,
            @Param("ignoredUntil") OffsetDateTime ignoredUntil);
}
