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
        Long bookNotes) {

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

    public ResolvedScope withMaxChunkIndex(Integer upperBound) {
        return new ResolvedScope(userId, level, bookId, bookTitle, spineIndex, spoilerGuard, upperBound,
                selection, graphAnchor, zoneId, requestId, allowExternalKnowledge, bookNotes);
    }

    public ResolvedScope withoutSelectionTail() {
        if (selection == null || selection.afterContext() == null) return this;
        // The reader extracts the tail from the entire chapter, not just the visible page.
        var focus = new SelectionAnchor(selection.quote(), selection.cfi(), selection.beforeContext(), null);
        return new ResolvedScope(userId, level, bookId, bookTitle, spineIndex, spoilerGuard, maxChunkIndex,
                focus, graphAnchor, zoneId, requestId, allowExternalKnowledge, bookNotes);
    }

    public boolean hasNoBookNotes() {
        return isBookLocked() && bookNotes != null && bookNotes == 0;
    }

    public Integer effectiveMaxSpine() {
        return spoilerGuard ? spineIndex : null;
    }
}
