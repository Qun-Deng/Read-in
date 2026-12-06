package com.readingagent.modules.rag.context;

import java.util.List;

public record ContextSnapshot(
        String recipeName,
        int recipeVersion,
        Long bookId,
        Integer maxChunkIndex,
        int totalTokens,
        List<Long> includedChunkIds,
        List<Long> omittedChunkIds,
        String omissionReason) {
}
