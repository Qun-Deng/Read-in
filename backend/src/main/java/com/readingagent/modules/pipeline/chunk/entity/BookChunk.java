package com.readingagent.modules.pipeline.chunk.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("book_chunks")
public class BookChunk {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long bookId;
    private Integer chunkIndex;
    @com.baomidou.mybatisplus.annotation.TableField(exist = false)
    private Integer directRank;
    private String chapterTitle;
    private String sectionRole;
    private String anchorJson;
    private String content;
    private String embedding;
    private String embeddingModel;
    private OffsetDateTime createdAt;
}
