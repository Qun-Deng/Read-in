package com.readingagent.modules.echo.tool;

public record CrossBookChunkSearchInput(
        String query,
        Long sourceBookId,
        int limit) {
}
