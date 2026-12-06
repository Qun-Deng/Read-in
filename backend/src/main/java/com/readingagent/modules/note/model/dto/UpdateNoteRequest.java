package com.readingagent.modules.note.model.dto;

import com.readingagent.modules.note.model.NoteColor;
import jakarta.validation.constraints.Size;

public record UpdateNoteRequest(
        @Size(max = 10000) String noteContent,
        NoteColor color) {
}
