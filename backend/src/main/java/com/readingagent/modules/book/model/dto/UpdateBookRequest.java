package com.readingagent.modules.book.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record UpdateBookRequest(
        @NotBlank(message = "书名不能为空")
        @Size(max = 255, message = "书名不能超过 255 个字符")
        String title) {
}
