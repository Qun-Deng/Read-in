package com.readingagent.modules.book.model.dto;

import com.readingagent.modules.book.model.ReadingStatus;
import jakarta.validation.constraints.NotNull;

public record UpdateBookStatusRequest(@NotNull ReadingStatus status) {
}
