package com.readingagent.modules.home;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

/** Everything the reading desk shows in one round trip. Lists are short and newest first. */
public record HomeVO(
        List<ContinueBook> continueReading,
        Rhythm rhythm,
        Counts counts,
        List<RecentNote> recentNotes,
        RecentReflection latestReflection,
        List<ConceptGlance> topConcepts,
        long linksThisWeek,
        FinishedBook lastFinished,
        BookPair latestPair) {

    public record FinishedBook(Long bookId, String title) {}
    public record BookPair(String sourceTitle, String targetTitle) {}

    /** progressPercent is null for a book never opened; lastReadAt likewise. */
    public record ContinueBook(Long bookId, String title, String author, String status,
                               BigDecimal progressPercent, OffsetDateTime lastReadAt,
                               Integer spineIndex, String chapterTitle, String parseStatus) {
    }

    /** Seconds read today and over the last seven local days; streak counts days up to today or yesterday. */
    public record Rhythm(long todaySeconds, long weekSeconds, int activeDaysThisWeek, int streakDays) {
    }

    public record Counts(long books, long notes, long reflections, long concepts, long links) {
    }

    public record RecentNote(Long id, Long bookId, String bookTitle, String chapterTitle, String quoteText,
                             String noteContent, String cfiRange, String color, OffsetDateTime createdAt) {
    }

    public record RecentReflection(Long id, Long bookId, String bookTitle, Integer spineIndex,
                                   String chapterTitle, String content, OffsetDateTime createdAt) {
    }

    /** books: how many books mention the concept. */
    public record ConceptGlance(Long id, String name, int books, int mentions) {
    }
}
