package com.readingagent.modules.chat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.readingagent.modules.chat.model.entity.ChatMessage;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ChatMessageMapper extends BaseMapper<ChatMessage> {

    @Select("""
            INSERT INTO chat_messages (
                session_id, user_id, request_id, role, review_spine_index,
                max_chunk_index, content, status, created_at, updated_at
            ) VALUES (
                #{sessionId}, #{userId}, #{requestId,typeHandler=com.readingagent.modules.chat.mapper.UuidTypeHandler},
                'USER', #{reviewSpineIndex}, #{maxChunkIndex}, #{content}, 'COMPLETED', #{now}, #{now}
            )
            ON CONFLICT (user_id, request_id, role) DO NOTHING
            RETURNING id
            """)
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    Long insertUserMessageIfAbsent(
            @Param("sessionId") Long sessionId,
            @Param("userId") Long userId,
            @Param("requestId") UUID requestId,
            @Param("reviewSpineIndex") Integer reviewSpineIndex,
            @Param("maxChunkIndex") Integer maxChunkIndex,
            @Param("content") String content,
            @Param("now") OffsetDateTime now);

    @Select("""
            INSERT INTO chat_messages (
                session_id, user_id, request_id, role, status, created_at, updated_at
            ) VALUES (
                #{sessionId}, #{userId}, #{requestId,typeHandler=com.readingagent.modules.chat.mapper.UuidTypeHandler},
                'ASSISTANT', 'PENDING', #{now}, #{now}
            )
            ON CONFLICT (user_id, request_id, role) DO NOTHING
            RETURNING id
            """)
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    Long insertPendingAssistantIfAbsent(
            @Param("sessionId") Long sessionId,
            @Param("userId") Long userId,
            @Param("requestId") UUID requestId,
            @Param("now") OffsetDateTime now);
}
