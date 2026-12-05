package com.readingagent.modules.pipeline.parser;

public record ParsedChunk(
        int chunkIndex,
        String chapterTitle,
        String content,
        SourceAnchor anchor) {
}
