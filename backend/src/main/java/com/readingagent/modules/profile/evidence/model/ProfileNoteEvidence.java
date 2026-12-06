package com.readingagent.modules.profile.evidence.model;

import java.time.OffsetDateTime;

public record ProfileNoteEvidence(
        Long noteId,
        Long bookId,
        String bookTitle,
        String chapterTitle,
        String quoteText,
        String noteContent,
        String color,
        OffsetDateTime createdAt) {

    public ProfileEvidenceRef evidence() {
        return new ProfileEvidenceRef(
                "N:" + noteId,
                ProfileEvidenceType.NOTE,
                noteId,
                bookId,
                bookTitle);
    }
}
