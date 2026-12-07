package com.readingagent.modules.plan.model;

import java.time.LocalDate;
import java.time.OffsetDateTime;

public record ReadingPlan(
        Long id, Long version, Status status, LocalDate startDate, LocalDate endDate,
        int dailyMinutes, Long sourceProposalId, OffsetDateTime createdAt, OffsetDateTime updatedAt) {

    public enum Status { ACTIVE, SUPERSEDED }
}
