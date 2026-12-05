package com.readingagent.modules.reading.model.vo;

public record ReadingStatsVO(
        Long totalSeconds,
        Long todaySeconds,
        Long totalSessions,
        Long finishedBooks) {
}
