package com.readingagent.modules.reading.model.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

public record RecordSessionRequest(
        @NotNull UUID clientSessionId,
        @NotNull OffsetDateTime startedAt,
        @NotNull LocalDate readDate,
        @NotNull @Min(1) @Max(7200) Integer durationSeconds,
        @Min(-840) @Max(840) Integer timezoneOffsetMinutes) {
}
