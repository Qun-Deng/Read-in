package com.readingagent.modules.graph.query;

/**
 * id is "type:refId" (book:3, concept:9, note:12, reflection:4, passage:88).
 * weight: mentions for concepts, connected items for books, 1 otherwise.
 * communityId: assigned GraphRAG theme community for CONCEPT nodes (null when unclustered).
 */
public record GraphNode(
        String id,
        GraphNodeType type,
        Long refId,
        String label,
        Long bookId,
        String bookTitle,
        String chapterTitle,
        String cfi,
        Integer spineIndex,
        int weight,
        Long communityId) {

    public GraphNode(
            String id,
            GraphNodeType type,
            Long refId,
            String label,
            Long bookId,
            String bookTitle,
            String chapterTitle,
            String cfi,
            Integer spineIndex,
            int weight) {
        this(id, type, refId, label, bookId, bookTitle, chapterTitle, cfi, spineIndex, weight, null);
    }
}
