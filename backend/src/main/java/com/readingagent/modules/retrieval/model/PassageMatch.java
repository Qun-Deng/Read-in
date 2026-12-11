package com.readingagent.modules.retrieval.model;

import com.readingagent.modules.pipeline.parser.SectionRole;
import com.readingagent.modules.pipeline.parser.SourceAnchor;

/**
 * Shared passage retrieval match returned by single-book, cross-book, and first-mention lookups.
 */
public record PassageMatch(
        Long chunkId,
        Long bookId,
        String bookTitle,
        int chunkIndex,
        SectionRole sectionRole,
        String content,
        SourceAnchor anchor) {

    public PassageMatch(
            Long chunkId,
            Long bookId,
            String bookTitle,
            String content,
            SourceAnchor anchor) {
        this(
                chunkId,
                bookId,
                bookTitle,
                anchor == null ? 0 : anchor.chunkIndex(),
                SectionRole.BODY,
                content,
                anchor);
    }
}
