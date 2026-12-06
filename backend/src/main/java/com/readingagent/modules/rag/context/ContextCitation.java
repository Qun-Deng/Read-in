package com.readingagent.modules.rag.context;

import com.readingagent.modules.pipeline.parser.SourceAnchor;

public record ContextCitation(
        String citationId,
        Long chunkId,
        Long bookId,
        String content,
        SourceAnchor anchor) {
}
