package com.readingagent.modules.chat.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("chat_message_citations")
public class ChatMessageCitation {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long messageId;
    private Long userId;
    private Long chunkId;
    private String citationLabel;
    private String agentExcerpt;
    private OffsetDateTime createdAt;
}
