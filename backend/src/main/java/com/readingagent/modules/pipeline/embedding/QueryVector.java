package com.readingagent.modules.pipeline.embedding;

import java.util.List;

/** Shared pgvector literal for cosine retrieval against the fixed vector(1536) index. */
public final class QueryVector {
    public static final int DIMENSIONS = 1536;

    private QueryVector() {}

    public static List<String> embed(EmbeddingClient client, List<String> queries) {
        var texts = queries.stream().map(query -> EmbeddingClient.queryText(client, query)).toList();
        List<float[]> vectors = client.embed(texts);
        if (vectors == null || vectors.size() != texts.size()) {
            throw new IllegalStateException("Embedding count mismatch");
        }
        return vectors.stream().map(QueryVector::encode).toList();
    }

    private static String encode(float[] vector) {
        if (vector == null || vector.length != DIMENSIONS) {
            throw new IllegalStateException("Expected one 1536-dimensional query embedding");
        }
        boolean nonzero = false;
        StringBuilder literal = new StringBuilder(vector.length * 10).append('[');
        for (int i = 0; i < vector.length; i++) {
            float value = vector[i];
            if (!Float.isFinite(value)) {
                throw new IllegalStateException("Query embedding must contain only finite values");
            }
            nonzero |= value != 0f;
            if (i > 0) literal.append(',');
            literal.append(value);
        }
        if (!nonzero) {
            throw new IllegalStateException("Query embedding must be nonzero for cosine retrieval");
        }
        return literal.append(']').toString();
    }
}
