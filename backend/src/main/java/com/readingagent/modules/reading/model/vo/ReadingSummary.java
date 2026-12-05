package com.readingagent.modules.reading.model.vo;

public record ReadingSummary(
        Long totalSeconds,
        Long todaySeconds,
        Long totalSessions) {
}
