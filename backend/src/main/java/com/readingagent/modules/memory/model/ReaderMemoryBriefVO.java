package com.readingagent.modules.memory.model;

import java.time.OffsetDateTime;

/**
 * Versioned, reader-editable {@code MEMORY.md} brief locked into the agent's L0 KV-cache prefix.
 */
public record ReaderMemoryBriefVO(
        long version,
        String contentMd,
        int tokenCount,
        OffsetDateTime userEditedAt,
        OffsetDateTime updatedAt) {
}
