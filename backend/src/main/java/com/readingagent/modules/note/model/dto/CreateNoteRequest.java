package com.readingagent.modules.note.model.dto;

import com.readingagent.modules.note.model.NoteColor;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateNoteRequest(
        @NotBlank @Size(max = 2048) String cfiRange,
        @NotBlank @Size(max = 10000) String quoteText,
        @Size(max = 255) String chapterTitle,
        @Size(max = 10000) String noteContent,
        @NotNull NoteColor color) {
}
