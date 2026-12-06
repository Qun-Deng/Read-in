package com.readingagent.modules.echo.model;

public record SourceNoteEvidence(
        Long noteId,
        Long bookId,
        String bookTitle,
        String cfiRange,
        String chapterTitle,
        String quoteText,
        String noteContent) {
}
