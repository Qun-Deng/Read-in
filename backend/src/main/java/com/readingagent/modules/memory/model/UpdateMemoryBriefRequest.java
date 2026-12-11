package com.readingagent.modules.memory.model;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Payload for {@code PUT /api/memory/brief} when the reader edits their MEMORY.md directly.
 */
public record UpdateMemoryBriefRequest(
        @NotNull(message = "contentMd is required")
        @Size(max = 12000, message = "contentMd must not exceed 12000 characters") String contentMd) {
}
