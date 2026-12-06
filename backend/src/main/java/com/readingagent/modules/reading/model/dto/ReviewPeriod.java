package com.readingagent.modules.reading.model.dto;

import jakarta.validation.constraints.NotNull;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import org.springframework.format.annotation.DateTimeFormat;

public record ReviewPeriod(
        @NotNull Period period,
        @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
    public enum Period { DAY, WEEK }

    public LocalDate startDate() {
        return period == Period.DAY ? date : date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    public LocalDate endDate() {
        return period == Period.DAY ? date : startDate().plusDays(6);
    }
}
