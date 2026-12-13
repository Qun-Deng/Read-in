package com.readingagent.modules.chat.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.readingagent.modules.readingagent.model.ReadingAgentResponseVO.TurnUsage;
import com.readingagent.modules.chat.mapper.UuidTypeHandler;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName(value = "chat_messages", autoResultMap = true)
public class ChatMessage {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long sessionId;
    private Long userId;
    @TableField(typeHandler = UuidTypeHandler.class)
    private UUID requestId;
    private Integer maxChunkIndex;
    private Integer reviewSpineIndex;
    private String role;
    private String content;
    private String status;
    private String errorMessage;
    @TableField(typeHandler = JacksonTypeHandler.class)
    private TurnUsage agentUsage;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
