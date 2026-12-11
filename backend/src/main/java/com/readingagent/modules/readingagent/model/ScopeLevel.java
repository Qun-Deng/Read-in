package com.readingagent.modules.readingagent.model;

/**
 * Granularity scope governing tool binding, spoiler boundaries, and context assembly topology.
 */
public enum ScopeLevel {
    SELECTION,
    CHAPTER,
    READ_SO_FAR,
    WHOLE_BOOK,
    LIBRARY;

    public boolean defaultSpoilerGuard() {
        return this == SELECTION || this == CHAPTER || this == READ_SO_FAR;
    }

    public boolean requiresBook() {
        return this != LIBRARY;
    }
}
