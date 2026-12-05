package com.readingagent.modules.pipeline.messaging;

public record BookParseMessage(Long bookId, Long userId, Long jobId) {
}
