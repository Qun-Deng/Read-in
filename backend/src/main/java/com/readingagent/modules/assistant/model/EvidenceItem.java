package com.readingagent.modules.assistant.model;

/**
 * One citable thing handed to the answer model. label is N#, R# or C#; exactly one of the ids is set.
 */
public record EvidenceItem(
        String label,
        EvidenceType type,
        Long noteId,
        Long reflectionId,
        Long chunkId,
        Long bookId,
        String bookTitle,
        String chapterTitle,
        String text,
        String cfi,
        Integer spineIndex) {

    public enum EvidenceType {
        NOTE,
        REFLECTION,
        PASSAGE
    }
}
