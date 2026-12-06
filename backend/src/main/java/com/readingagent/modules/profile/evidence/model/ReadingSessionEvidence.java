package com.readingagent.modules.profile.evidence.model;

import java.time.LocalDate;
import java.time.LocalDateTime;

public record ReadingSessionEvidence(
        Long sessionId,
        Long bookId,
        int durationSeconds,
        LocalDate readDate,
        LocalDateTime localStartedAt) {

    public ProfileEvidenceRef evidence() {
        return new ProfileEvidenceRef(
                "S:" + sessionId,
                ProfileEvidenceType.READING_SESSION,
                sessionId,
                bookId,
                "阅读 " + durationSeconds + " 秒");
    }
}
