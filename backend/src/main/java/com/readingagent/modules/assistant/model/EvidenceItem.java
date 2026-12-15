package com.readingagent.modules.assistant.model;

import com.readingagent.modules.note.model.NoteColor;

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
        Integer spineIndex,
        NoteColor color) {

    public EvidenceItem(String label, EvidenceType type, Long noteId, Long reflectionId, Long chunkId,
                        Long bookId, String bookTitle, String chapterTitle, String text, String cfi, Integer spineIndex) {
        this(label, type, noteId, reflectionId, chunkId, bookId, bookTitle, chapterTitle, text, cfi, spineIndex, null);
    }

    public EvidenceItem withLabel(String newLabel) {
        return new EvidenceItem(newLabel, type, noteId, reflectionId, chunkId, bookId, bookTitle,
                chapterTitle, text, cfi, spineIndex, color);
    }

    public EvidenceItem withText(String excerpt) {
        return new EvidenceItem(label, type, noteId, reflectionId, chunkId, bookId, bookTitle,
                chapterTitle, excerpt, cfi, spineIndex, color);
    }

    public enum EvidenceType {
        NOTE,
        REFLECTION,
        PASSAGE
    }
}
