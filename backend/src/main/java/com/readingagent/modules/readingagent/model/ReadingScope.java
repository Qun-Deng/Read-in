package com.readingagent.modules.readingagent.model;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;

/**
 * Client-supplied scope descriptor for a unified {@code /api/agent/stream} turn.
 */
public record ReadingScope(
        ScopeLevel level,
        Long bookId,
        Integer spineIndex,
        Boolean spoilerGuard,
        Double chapterFraction,
        @Size(max = 500) String pageAnchorExcerpt,
        Integer maxChunkIndex,
        @Valid SelectionAnchor selection,
        @Valid GraphAnchor graphAnchor,
        Boolean allowExternalKnowledge) {

    public ReadingScope(
            ScopeLevel level,
            Long bookId,
            Integer spineIndex,
            Boolean spoilerGuard,
            Double chapterFraction,
            String pageAnchorExcerpt,
            Integer maxChunkIndex,
            SelectionAnchor selection,
            GraphAnchor graphAnchor) {
        this(level, bookId, spineIndex, spoilerGuard, chapterFraction, pageAnchorExcerpt,
                maxChunkIndex, selection, graphAnchor, false);
    }

    public ScopeLevel effectiveLevel() {
        if (level != null) {
            return level;
        }
        return bookId != null ? ScopeLevel.READ_SO_FAR : ScopeLevel.LIBRARY;
    }

    public boolean effectiveSpoilerGuard() {
        ScopeLevel resolved = effectiveLevel();
        if (resolved == ScopeLevel.LIBRARY) {
            return false;
        }
        return spoilerGuard != null ? spoilerGuard : resolved.defaultSpoilerGuard();
    }

    public boolean effectiveAllowExternalKnowledge() {
        return Boolean.TRUE.equals(allowExternalKnowledge);
    }

    public static ReadingScope library() {
        return new ReadingScope(ScopeLevel.LIBRARY, null, null, false, null, null, null, null, null, false);
    }
}
