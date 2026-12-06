package com.readingagent.modules.echo.model;

public record EchoCandidate(
        String key,
        EchoCandidateType type,
        Long id,
        Long bookId,
        String bookTitle,
        String cfiRange,
        String chapterTitle,
        Integer spineIndex,
        String quoteText,
        String content) {
}
