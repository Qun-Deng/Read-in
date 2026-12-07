package com.readingagent.modules.graph.query;

/** A relation of one note, seen from that note: "other" is the far end. */
public record RelatedLinkVO(
        Long linkId,
        String relationType,
        String explanation,
        GraphNode other) {
}
