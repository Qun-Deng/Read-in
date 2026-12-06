package com.readingagent.modules.echo.tool;

public record CrossBookNoteSearchInput(
        String query,
        Long sourceNoteId,
        Long sourceBookId,
        int limit) {
}
