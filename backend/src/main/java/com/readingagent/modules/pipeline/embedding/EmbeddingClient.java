package com.readingagent.modules.pipeline.embedding;

import java.util.List;

public interface EmbeddingClient {

    List<float[]> embed(List<String> texts);

    String modelName();

    int dimensions();

    /**
     * Text placed before a search query (never a passage) for models trained with a query
     * instruction, such as BGE; empty for symmetric models.
     */
    default String queryInstruction() {
        return "";
    }

    /** The text to embed for a search query. */
    static String queryText(EmbeddingClient client, String query) {
        String instruction = client.queryInstruction();
        return instruction == null || instruction.isEmpty() ? query : instruction + query;
    }
}
