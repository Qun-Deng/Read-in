package com.readingagent.modules.echo.model.vo;

public record EchoEvidenceVO(
        Long noteId,
        Long chunkId,
        Long bookId,
        String bookTitle,
        String cfiRange,
        String chapterTitle,
        Integer spineIndex,
        String quoteText,
        String content) {
}
