package com.readingagent.modules.readingagent.model;

import java.time.ZoneId;
import java.util.UUID;

/**
 * Server-verified, immutable execution scope bound into Spring AI {@code ToolContext}.
 * Tools MUST read tenant/book/spoiler constraints exclusively from this record, never from LLM arguments.
 */
public record ResolvedScope(
        long userId,
        ScopeLevel level,
        Long bookId,
        String bookTitle,
        Integer spineIndex,
        boolean spoilerGuard,
        Integer maxChunkIndex,
        SelectionAnchor selection,
        GraphAnchor graphAnchor,
        ZoneId zoneId,
        UUID requestId,
        boolean allowExternalKnowledge,
        Long bookNotes,
        Integer visibleChars,
        Integer chapterStart) {

    public ResolvedScope(long userId, ScopeLevel level, Long bookId, String bookTitle, Integer spineIndex,
                         boolean spoilerGuard, Integer maxChunkIndex, SelectionAnchor selection, GraphAnchor graphAnchor,
                         ZoneId zoneId, UUID requestId, boolean allowExternalKnowledge, Long bookNotes, Integer visibleChars) {
        this(userId, level, bookId, bookTitle, spineIndex, spoilerGuard, maxChunkIndex, selection, graphAnchor,
                zoneId, requestId, allowExternalKnowledge, bookNotes, visibleChars, null);
    }

    public ResolvedScope {
        if (level == ScopeLevel.CHAPTER) {
            spoilerGuard = true;
            selection = null;
            graphAnchor = null;
        }
        if (spoilerGuard && selection != null && selection.afterContext() != null) {
            selection = new SelectionAnchor(selection.quote(), selection.cfi(), selection.beforeContext(), null);
        }
    }

    public ResolvedScope(long userId, ScopeLevel level, Long bookId, String bookTitle, Integer spineIndex,
                         boolean spoilerGuard, Integer maxChunkIndex, SelectionAnchor selection, GraphAnchor graphAnchor,
                         ZoneId zoneId, UUID requestId, boolean allowExternalKnowledge, Long bookNotes) {
        this(userId, level, bookId, bookTitle, spineIndex, spoilerGuard, maxChunkIndex, selection, graphAnchor,
                zoneId, requestId, allowExternalKnowledge, bookNotes, null);
    }

    public ResolvedScope(
            long userId,
            ScopeLevel level,
            Long bookId,
            String bookTitle,
            Integer spineIndex,
            boolean spoilerGuard,
            Integer maxChunkIndex,
            SelectionAnchor selection,
            GraphAnchor graphAnchor,
            ZoneId zoneId,
            UUID requestId,
            boolean allowExternalKnowledge) {
        this(userId, level, bookId, bookTitle, spineIndex, spoilerGuard, maxChunkIndex,
                selection, graphAnchor, zoneId, requestId, allowExternalKnowledge, null);
    }

    public ResolvedScope(
            long userId,
            ScopeLevel level,
            Long bookId,
            String bookTitle,
            Integer spineIndex,
            boolean spoilerGuard,
            Integer maxChunkIndex,
            SelectionAnchor selection,
            GraphAnchor graphAnchor,
            ZoneId zoneId,
            UUID requestId) {
        this(userId, level, bookId, bookTitle, spineIndex, spoilerGuard, maxChunkIndex,
                selection, graphAnchor, zoneId, requestId, false);
    }

    public boolean isBookLocked() {
        return level != ScopeLevel.LIBRARY && bookId != null;
    }

    public boolean hasNoVerifiedText() {
        return spoilerGuard && (spineIndex == null || maxChunkIndex == null || (chapterOnly() && chapterStart == null));
    }

    public boolean chapterOnly() {
        return level == ScopeLevel.CHAPTER;
    }

    public boolean insideChapter(Integer spine, Integer chunk) {
        return !chapterOnly() || (chapterStart != null && spineIndex != null && spineIndex.equals(spine)
                && chunk != null && chunk >= chapterStart && maxChunkIndex != null && chunk <= maxChunkIndex);
    }

    public boolean hasNoBookNotes() {
        return isBookLocked() && bookNotes != null && bookNotes == 0;
    }

    public Integer effectiveMaxSpine() {
        if (!spoilerGuard) return null;
        return spineIndex == null ? 0 : Math.max(0, spineIndex - 1);
    }
}
