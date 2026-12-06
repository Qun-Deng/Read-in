package com.readingagent.modules.echo.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("cross_book_echoes")
public class CrossBookEcho {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long sourceNoteId;
    private Long sourceBookId;
    private String candidateType;
    private Long candidateNoteId;
    private Long candidateChunkId;
    private String relationType;
    private String explanation;
    private String status;
    private String dedupKey;
    private OffsetDateTime ignoredUntil;
    private OffsetDateTime savedAt;
    private OffsetDateTime ignoredAt;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
