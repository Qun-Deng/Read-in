package com.readingagent.modules.reflection.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("reading_reflections")
public class ReadingReflection {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long bookId;
    /** Spine index of the chapter; null for a whole-book reflection. */
    private Integer spineIndex;
    private String chapterTitle;
    private String content;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
