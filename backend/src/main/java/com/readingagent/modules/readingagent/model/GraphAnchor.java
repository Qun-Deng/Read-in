package com.readingagent.modules.readingagent.model;

import jakarta.validation.constraints.Size;

/**
 * Optional knowledge-graph anchor when the reader starts a conversation from a concept, note, link or community.
 */
public record GraphAnchor(
        @Size(max = 200) String concept,
        Long noteId,
        Long linkId,
        Long communityId) {
}
