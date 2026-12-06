package com.readingagent.modules.agent.tool;

public record CrossBookChunkRow(
        Long chunkId,
        Long bookId,
        String bookTitle,
        String content,
        String anchorJson) {
}
