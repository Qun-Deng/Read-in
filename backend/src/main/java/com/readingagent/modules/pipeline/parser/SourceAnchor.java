package com.readingagent.modules.pipeline.parser;

public record SourceAnchor(
        String chapterTitle,
        int spineIndex,
        int chunkIndex,
        String excerpt,
        Layout layout) {
    public SourceAnchor(String chapterTitle, int spineIndex, int chunkIndex, String excerpt) {
        this(chapterTitle, spineIndex, chunkIndex, excerpt, null);
    }

    /** UTF-16 offsets in the normalized logical section, not raw XHTML bytes or CFI positions. */
    public record Layout(String entryPath, int section, int paragraph, int start, int end,
                         int parentStart, int parentEnd) {}
}
