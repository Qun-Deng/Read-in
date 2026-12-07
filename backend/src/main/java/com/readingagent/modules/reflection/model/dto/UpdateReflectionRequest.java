package com.readingagent.modules.reflection.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record UpdateReflectionRequest(@NotBlank @Size(max = 10000) String content) {
}
