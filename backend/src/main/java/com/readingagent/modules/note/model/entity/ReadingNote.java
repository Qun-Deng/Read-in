package com.readingagent.modules.note.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("reading_notes")
public class ReadingNote {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long bookId;
    private String cfi;
    private String quote;
    private String chapterTitle;
    private String content;
    private String color;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
