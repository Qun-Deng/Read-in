package com.readingagent.modules.chat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.readingagent.modules.chat.model.entity.ChatSession;
import java.time.OffsetDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ChatSessionMapper extends BaseMapper<ChatSession> {

    @Select("""
            SELECT s.id, s.created_at, s.updated_at,
                   (SELECT LEFT(m.content, 160)
                    FROM chat_messages m
                    WHERE m.session_id = s.id AND m.user_id = s.user_id AND m.role = 'USER'
                    ORDER BY m.created_at DESC, m.id DESC
                    LIMIT 1) AS preview,
                   (SELECT COUNT(*)
                    FROM chat_messages m
                    WHERE m.session_id = s.id AND m.user_id = s.user_id AND m.role = 'USER') AS question_count
            FROM chat_sessions s
            WHERE s.user_id = #{userId} AND s.book_id = #{bookId}
            ORDER BY s.updated_at DESC, s.id DESC
            LIMIT 20
            """)
    @ConstructorArgs({
            @Arg(column = "id", javaType = Long.class),
            @Arg(column = "preview", javaType = String.class),
            @Arg(column = "question_count", javaType = long.class),
            @Arg(column = "created_at", javaType = OffsetDateTime.class),
            @Arg(column = "updated_at", javaType = OffsetDateTime.class)
    })
    List<SummaryRow> summaries(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId);

    record SummaryRow(
            Long id,
            String preview,
            long questionCount,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }
}
