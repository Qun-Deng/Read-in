package com.readingagent.modules.echo.tool;

/** Searches the reader's other books, or with {@code sameBook} the source note's own book. */
public record CrossBookNoteSearchInput(
        String query,
        Long sourceNoteId,
        Long sourceBookId,
        int limit,
        boolean sameBook) {

    public CrossBookNoteSearchInput(String query, Long sourceNoteId, Long sourceBookId, int limit) {
        this(query, sourceNoteId, sourceBookId, limit, false);
    }
}
