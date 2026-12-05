package com.readingagent.modules.reading.model.vo;

import java.time.LocalDate;

public record DailyReadingVO(
        LocalDate date,
        Long totalSeconds) {
}
