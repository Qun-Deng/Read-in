package com.readingagent.modules.pipeline.parser;

public record ParsedChunk(
        int chunkIndex,
        String chapterTitle,
        String content,
        SourceAnchor anchor,
        SectionRole sectionRole) {

    public ParsedChunk(int chunkIndex, String chapterTitle, String content, SourceAnchor anchor) {
        this(chunkIndex, chapterTitle, content, anchor, SectionRole.BODY);
    }

    public ParsedChunk {
        if (sectionRole == null) {
            sectionRole = SectionRole.BODY;
        }
    }

    /**
     * Contextualized text for vector embedding: prepends book, chapter, and structural section role
     * without mutating the stored source passage used for grounded citations.
     */
    public String embeddingText(String bookTitle) {
        if (bookTitle == null || bookTitle.isBlank()) {
            return content;
        }
        String role = sectionRole.displayLabel();
        String header = (chapterTitle == null || chapterTitle.isBlank())
                ? "[" + bookTitle.trim() + " | " + role + "]"
                : "[" + bookTitle.trim() + " | " + chapterTitle.trim() + " | " + role + "]";
        return header + "\n" + content;
    }
}
