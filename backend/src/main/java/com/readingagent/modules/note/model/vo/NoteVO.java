package com.readingagent.modules.note.model.vo;

import com.readingagent.modules.note.model.entity.ReadingNote;
import java.time.OffsetDateTime;

public record NoteVO(
        Long id,
        Long bookId,
        String cfi,
        String quote,
        String content,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    public static NoteVO from(ReadingNote note) {
        return new NoteVO(note.getId(), note.getBookId(), note.getCfi(), note.getQuote(),
                note.getContent(), note.getCreatedAt(), note.getUpdatedAt());
    }
}
