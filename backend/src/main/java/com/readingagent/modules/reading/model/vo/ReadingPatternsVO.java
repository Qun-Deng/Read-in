package com.readingagent.modules.reading.model.vo;

import java.time.LocalDate;
import java.util.List;

public record ReadingPatternsVO(
        LocalDate startDate, LocalDate endDate,
        long totalSeconds, long totalSessions, int activeDays,
        List<DailyReadingVO> daily, List<BookTotal> books, List<HourTotal> hours) {

    public record BookTotal(long bookId, String title, long totalSeconds) {}

    public record HourTotal(int hour, long totalSeconds) {}
}
