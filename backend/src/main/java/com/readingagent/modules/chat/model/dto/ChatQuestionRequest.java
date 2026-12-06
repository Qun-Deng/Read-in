package com.readingagent.modules.chat.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record ChatQuestionRequest(
        Long sessionId,
        @NotNull UUID requestId,
        @NotBlank @Size(max = 4000) String question,
        @PositiveOrZero Integer maxChunkIndex,
        @Positive Integer reviewSpineIndex) {
}
