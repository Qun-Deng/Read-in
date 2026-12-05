package com.readingagent.modules.book.model.vo;

import java.time.OffsetDateTime;

public record BookVO(
        Long id,
        String title,
        String fileName,
        Long fileSize,
        String status,
        OffsetDateTime createdAt) {
}
