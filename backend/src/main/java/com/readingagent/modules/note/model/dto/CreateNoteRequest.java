package com.readingagent.modules.note.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateNoteRequest(
        @Size(max = 2048) String cfi,
        @Size(max = 10000) String quote,
        @NotBlank @Size(max = 10000) String content) {
}
