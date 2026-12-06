package com.readingagent.modules.reading.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("reading_sessions")
public class ReadingSession {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long bookId;
    private UUID clientSessionId;
    private OffsetDateTime startedAt;
    private LocalDate readDate;
    private LocalDateTime localStartedAt;
    private Integer durationSeconds;
    private OffsetDateTime createdAt;
}
