package com.readingagent.modules.note.model.vo;

import com.readingagent.modules.note.model.NoteColor;
import com.readingagent.modules.note.model.entity.ReadingNote;
import java.time.OffsetDateTime;

public record NoteVO(
        Long id,
        Long bookId,
        String cfiRange,
        String quoteText,
        String chapterTitle,
        String noteContent,
        NoteColor color,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    public static NoteVO from(ReadingNote note) {
        return new NoteVO(note.getId(), note.getBookId(), note.getCfi(), note.getQuote(),
                note.getChapterTitle(), note.getContent(), NoteColor.valueOf(note.getColor()),
                note.getCreatedAt(), note.getUpdatedAt());
    }
}
