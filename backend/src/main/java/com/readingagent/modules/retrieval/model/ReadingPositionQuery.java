package com.readingagent.modules.retrieval.model;

/**
 * Only the visible text can establish a position within the current spine.
 */
public record ReadingPositionQuery(
        Long bookId,
        Integer explicitMaxChunkIndex,
        Integer spineIndex,
        String anchorExcerpt) {
}
