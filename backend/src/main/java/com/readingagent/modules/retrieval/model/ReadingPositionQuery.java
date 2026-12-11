package com.readingagent.modules.retrieval.model;

/**
 * Input describing a reader's current position inside a book for spoiler-safe chunk boundary resolution.
 */
public record ReadingPositionQuery(
        Long bookId,
        Integer explicitMaxChunkIndex,
        Integer spineIndex,
        String anchorExcerpt,
        Double chapterFraction,
        boolean spoilerGuard) {

    public static ReadingPositionQuery unbounded(Long bookId) {
        return new ReadingPositionQuery(bookId, null, null, null, null, false);
    }

    public static ReadingPositionQuery of(
            Long bookId,
            Integer spineIndex,
            String anchorExcerpt,
            Double chapterFraction,
            boolean spoilerGuard) {
        return new ReadingPositionQuery(bookId, null, spineIndex, anchorExcerpt, chapterFraction, spoilerGuard);
    }
}
