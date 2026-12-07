package com.readingagent.modules.graph.query;

/**
 * MENTIONS: a book, note or reflection is about a concept.
 * RELATES: a judged relation; linkId is set on single links (deletable), null on book-to-book aggregates.
 */
public record GraphEdge(
        String id,
        String source,
        String target,
        String type,
        String relationType,
        String explanation,
        Long linkId,
        int weight) {
}
