package com.readingagent.modules.reflection.model.vo;

import java.time.OffsetDateTime;

public record ReflectionVO(
        Long id,
        Long bookId,
        String bookTitle,
        Integer spineIndex,
        String chapterTitle,
        String content,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
