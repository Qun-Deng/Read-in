package com.readingagent.modules.note.model.dto;

import jakarta.validation.constraints.Size;

public record UpdateNoteRequest(
        @Size(max = 2048) String cfi,
        @Size(max = 10000) String quote,
        @Size(max = 10000) String content) {
}
