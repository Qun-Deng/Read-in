package com.readingagent.modules.profile.evidence.model;

import java.math.BigDecimal;

public record BookEngagementEvidence(
        Long bookId,
        String title,
        String readingStatus,
        long readingSeconds,
        BigDecimal progressPercent,
        int noteCount,
        int savedEchoCount) {

    public ProfileEvidenceRef evidence() {
        return new ProfileEvidenceRef(
                "B:" + bookId,
                ProfileEvidenceType.BOOK,
                bookId,
                bookId,
                title);
    }
}
