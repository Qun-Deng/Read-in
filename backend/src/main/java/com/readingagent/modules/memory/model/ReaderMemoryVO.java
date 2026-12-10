package com.readingagent.modules.memory.model;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

public record ReaderMemoryVO(
        Long id,
        MemoryType type,
        String content,
        Long sourceSessionId,
        List<Long> bookIds,
        BigDecimal salience,
        OffsetDateTime lastAccessedAt,
        OffsetDateTime createdAt) {

    public ReaderMemoryVO {
        bookIds = bookIds == null ? List.of() : List.copyOf(bookIds);
    }
}
