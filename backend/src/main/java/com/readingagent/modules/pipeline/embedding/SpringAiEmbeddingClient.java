package com.readingagent.modules.pipeline.embedding;

import com.readingagent.modules.ai.resilience.LlmResilienceGuard;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
    private static final Logger log = LoggerFactory.getLogger(SpringAiEmbeddingClient.class);
    private static final long UNAVAILABLE_COOLDOWN_MS = Duration.ofMinutes(10).toMillis();

    private final EmbeddingModel embeddingModel;
    private final String modelName;
    private final int dimensions;
    private final String queryInstruction;
    private final boolean zeroPad;
    private final LlmResilienceGuard resilienceGuard;
    private final AtomicLong unavailableUntilMs = new AtomicLong(0L);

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
        long now = System.currentTimeMillis();
        if (unavailableUntilMs.get() > now) {
            throw new IllegalStateException("Embedding endpoint temporarily disabled after non-transient 404");
        }
        List<float[]> vectors;
        try {
            vectors = resilienceGuard != null
                    ? resilienceGuard.executeEmbedding("embedding.batch", () -> embeddingModel.embed(texts))
                    : embeddingModel.embed(texts);
        } catch (RuntimeException exception) {
            if (isNonTransientUnavailable(exception)) {
                unavailableUntilMs.set(now + UNAVAILABLE_COOLDOWN_MS);
                log.info("Embedding model '{}' returned non-transient unavailable error; pausing embedding calls for 10m",
                        modelName);
            }
            throw exception;
        }
        if (!zeroPad) {
            return vectors;
        }
        List<float[]> padded = new ArrayList<>(vectors.size());
        for (float[] vector : vectors) {
            padded.add(vector.length < dimensions ? Arrays.copyOf(vector, dimensions) : vector);
        }
        return padded;
    }

    private static boolean isNonTransientUnavailable(Throwable error) {
        Throwable cursor = error;
        for (int depth = 0; cursor != null && depth < 6; depth++) {
            String msg = cursor.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase();
                if (lower.contains("http 404") || lower.contains("not_found_error")
                        || lower.contains("model_not_found") || lower.contains("does not exist")) {
                    return true;
                }
            }
            cursor = cursor.getCause();
        }
        return false;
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
