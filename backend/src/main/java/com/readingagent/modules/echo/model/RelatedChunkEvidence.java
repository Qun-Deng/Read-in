package com.readingagent.modules.echo.model;

import com.readingagent.modules.pipeline.parser.SourceAnchor;

public record RelatedChunkEvidence(
        Long chunkId,
        Long bookId,
        String bookTitle,
        String content,
        SourceAnchor anchor) {
}
