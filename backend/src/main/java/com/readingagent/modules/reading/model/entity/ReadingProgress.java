package com.readingagent.modules.reading.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("reading_progress")
public class ReadingProgress {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long bookId;
    private String cfi;
    private BigDecimal progressPercent;
    private Integer spineIndex;
    private OffsetDateTime clientUpdatedAt;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
