package com.readingagent.modules.profile.evidence.model;

import java.util.List;

public record ReadingBehaviorSummary(
        long totalSessions,
        int activeDays,
        long averageSessionSeconds,
        Integer preferredHour,
        List<ReadingSessionEvidence> sessions) {
}
