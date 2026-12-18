package com.readingagent.modules.pipeline.embedding;

/** No provider request was made: the configured embedding endpoint is cooling down. */
public final class EmbeddingCooldownException extends RuntimeException {
    public EmbeddingCooldownException() {
        super("Embedding endpoint temporarily disabled after provider 404");
    }
}
