package com.readingagent.modules.rag.model;

import com.readingagent.modules.pipeline.parser.SourceAnchor;

public record RetrievedChunk(Long chunkId, Long bookId, String content, SourceAnchor anchor, String sectionRole) {
    public RetrievedChunk(Long chunkId, Long bookId, String content, SourceAnchor anchor) {
        this(chunkId, bookId, content, anchor, null);
    }
}
