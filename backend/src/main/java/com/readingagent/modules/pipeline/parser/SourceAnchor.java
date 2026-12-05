package com.readingagent.modules.pipeline.parser;

public record SourceAnchor(
        String chapterTitle,
        int spineIndex,
        int chunkIndex,
        String excerpt) {
}
