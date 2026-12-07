package com.readingagent.modules.plan.model;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

public record InitialPlanInput(
        LocalDate startDate,
        int days,
        int dailyMinutes,
        List<Long> selectedBookIds) implements PlanProposalInput {

    public InitialPlanInput {
        if (startDate == null) {
            throw new IllegalArgumentException("startDate is required");
        }
        if (days < 7 || days > 30) {
            throw new IllegalArgumentException("days must be between 7 and 30");
        }
        if (dailyMinutes < 10 || dailyMinutes > 120) {
            throw new IllegalArgumentException("dailyMinutes must be between 10 and 120");
        }
        selectedBookIds = selectedBookIds == null
                ? List.of()
                : selectedBookIds.stream()
                        .filter(Objects::nonNull)
                        .distinct()
                        .sorted()
                        .toList();
        if (selectedBookIds.size() > 20) {
            throw new IllegalArgumentException("selectedBookIds must contain at most 20 books");
        }
        if (selectedBookIds.stream().anyMatch(bookId -> bookId <= 0)) {
            throw new IllegalArgumentException("selectedBookIds must contain positive IDs");
        }
    }

    public LocalDate endDate() {
        return startDate.plusDays(days - 1L);
    }
}
