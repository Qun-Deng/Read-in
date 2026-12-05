package com.readingagent.modules.reading.model.vo;

import com.readingagent.modules.reading.model.entity.ReadingSession;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

public record ReadingSessionVO(
        Long id,
        Long bookId,
        UUID clientSessionId,
        OffsetDateTime startedAt,
        LocalDate readDate,
        Integer durationSeconds) {

    public static ReadingSessionVO from(ReadingSession session) {
        return new ReadingSessionVO(session.getId(), session.getBookId(),
                session.getClientSessionId(), session.getStartedAt(),
                session.getReadDate(), session.getDurationSeconds());
    }
}
