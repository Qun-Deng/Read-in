package com.readingagent.modules.book.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("books")
public class Book {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String title;
    private String author;
    private String originalFilename;
    private String objectKey;
    private String fileHash;
    private Long fileSize;
    private String contentType;
    private String readingStatus;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
