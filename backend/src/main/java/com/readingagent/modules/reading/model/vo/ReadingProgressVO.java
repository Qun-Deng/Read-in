package com.readingagent.modules.reading.model.vo;

import com.readingagent.modules.reading.model.entity.ReadingProgress;
import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record ReadingProgressVO(
        Long bookId,
        String cfi,
        BigDecimal progressPercent,
        Integer spineIndex,
        OffsetDateTime clientUpdatedAt,
        OffsetDateTime updatedAt,
        OffsetDateTime lastReadAt) {

    public static ReadingProgressVO from(ReadingProgress progress) {
        return from(progress, null);
    }

    public static ReadingProgressVO from(ReadingProgress progress, OffsetDateTime lastSessionEnd) {
        var lastRead = progress.getClientUpdatedAt();
        if (lastSessionEnd != null && (lastRead == null || lastSessionEnd.isAfter(lastRead))) lastRead = lastSessionEnd;
        return new ReadingProgressVO(progress.getBookId(), progress.getCfi(),
                progress.getProgressPercent(), progress.getSpineIndex(),
                progress.getClientUpdatedAt(), progress.getUpdatedAt(), lastRead);
    }
}
