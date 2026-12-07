package com.readingagent.modules.reflection.model.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** {@code spineIndex} null means the reflection is about the whole book. */
public record CreateReflectionRequest(
        @Min(0) Integer spineIndex,
        @Size(max = 255) String chapterTitle,
        @NotBlank @Size(max = 10000) String content) {
}
