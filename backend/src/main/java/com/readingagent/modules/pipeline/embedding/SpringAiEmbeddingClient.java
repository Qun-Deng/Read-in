package com.readingagent.modules.pipeline.embedding;

import com.readingagent.modules.ai.resilience.LlmResilienceGuard;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Embeddings from any OpenAI-compatible endpoint (OpenAI, or a local text-embeddings-inference server).
 * With zero-pad enabled, a model with fewer dimensions than the vector column is padded with zeros,
 * which leaves every cosine similarity unchanged.
 *
 * <p>Registered unconditionally: the OpenAI starter always provides an EmbeddingModel, and a
 * {@code @ConditionalOnBean} on a scanned component is evaluated before auto-configuration, so it
 * never saw that model and left the application without an embedding client.
 */
@Service
public class SpringAiEmbeddingClient implements EmbeddingClient {
    private final EmbeddingModel embeddingModel;
    private final String modelName;
    private final int dimensions;
    private final String queryInstruction;
    private final boolean zeroPad;
    private final LlmResilienceGuard resilienceGuard;

    public SpringAiEmbeddingClient(
            EmbeddingModel embeddingModel,
            @Value("${pipeline.embedding.model}") String modelName,
            @Value("${pipeline.embedding.expected-dimensions}") int dimensions,
            @Value("${pipeline.embedding.query-instruction:}") String queryInstruction,
            @Value("${pipeline.embedding.zero-pad:false}") boolean zeroPad) {
        this(embeddingModel, modelName, dimensions, queryInstruction, zeroPad, Optional.empty());
    }

    @Autowired
    public SpringAiEmbeddingClient(
            EmbeddingModel embeddingModel,
            @Value("${pipeline.embedding.model}") String modelName,
            @Value("${pipeline.embedding.expected-dimensions}") int dimensions,
            @Value("${pipeline.embedding.query-instruction:}") String queryInstruction,
            @Value("${pipeline.embedding.zero-pad:false}") boolean zeroPad,
            Optional<LlmResilienceGuard> resilienceGuard) {
        this.embeddingModel = embeddingModel;
        this.modelName = modelName;
        this.dimensions = dimensions;
        this.queryInstruction = queryInstruction == null ? "" : queryInstruction;
        this.zeroPad = zeroPad;
        this.resilienceGuard = resilienceGuard == null ? null : resilienceGuard.orElse(null);
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        List<float[]> vectors = resilienceGuard != null
                ? resilienceGuard.executeEmbedding("embedding.batch", () -> embeddingModel.embed(texts))
                : embeddingModel.embed(texts);
        if (!zeroPad) {
            return vectors;
        }
        List<float[]> padded = new ArrayList<>(vectors.size());
        for (float[] vector : vectors) {
            padded.add(vector.length < dimensions ? Arrays.copyOf(vector, dimensions) : vector);
        }
        return padded;
    }

    @Override
    public String queryInstruction() {
        return queryInstruction;
    }

    @Override
    public String modelName() {
        return modelName;
    }

    @Override
    public int dimensions() {
        return dimensions;
    }
}
