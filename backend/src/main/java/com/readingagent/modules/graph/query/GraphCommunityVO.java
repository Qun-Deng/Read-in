package com.readingagent.modules.graph.query;

import java.util.List;

/** One Louvain-detected thematic cluster across the reader's books, with its GraphRAG summary. */
public record GraphCommunityVO(
        Long id,
        int communityIndex,
        String title,
        String summary,
        int conceptCount,
        int bookCount,
        double modularityScore,
        List<String> concepts,
        List<String> bookTitles) {

    public GraphCommunityVO {
        concepts = concepts == null ? List.of() : List.copyOf(concepts);
        bookTitles = bookTitles == null ? List.of() : List.copyOf(bookTitles);
    }
}
