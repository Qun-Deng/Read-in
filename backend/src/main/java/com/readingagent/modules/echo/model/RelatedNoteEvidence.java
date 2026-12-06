package com.readingagent.modules.echo.model;

public record RelatedNoteEvidence(
        Long noteId,
        Long bookId,
        String bookTitle,
        String cfiRange,
        String chapterTitle,
        String quoteText,
        String noteContent,
        double similarity) {
}
