package com.readingagent.modules.note.model.vo;

import java.time.OffsetDateTime;

public record NoteWithBookVO(
        Long id,
        Long bookId,
        String bookTitle,
        String cfiRange,
        String chapterTitle,
        String quoteText,
        String noteContent,
        String color,
        OffsetDateTime createdAt) {
}
