package com.readingagent.modules.note.model.vo;

import java.time.OffsetDateTime;

public record NoteWithBookVO(
        Long id,
        Long bookId,
        String bookTitle,
        String cfi,
        String quote,
        String content,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
