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
        OffsetDateTime updatedAt) {

    public static ReadingProgressVO from(ReadingProgress progress) {
        return new ReadingProgressVO(progress.getBookId(), progress.getCfi(),
                progress.getProgressPercent(), progress.getSpineIndex(),
                progress.getClientUpdatedAt(), progress.getUpdatedAt());
    }
}
