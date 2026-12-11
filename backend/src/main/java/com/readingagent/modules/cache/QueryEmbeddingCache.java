package com.readingagent.modules.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.stats.CacheStats;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import java.text.Normalizer;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * L1 local Caffeine cache for 1536-dimensional query embeddings.
 * Deduplicates identical or whitespace-equivalent queries across passage retrieval,
 * note search, and episodic memory recall within the same turn or session window.
 */
@Service
public class QueryEmbeddingCache {
    private static final Logger log = LoggerFactory.getLogger(QueryEmbeddingCache.class);
    private static final int VECTOR_DIMENSIONS = 1536;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    public record CacheKey(String modelName, String normalizedQuery) {
    }

    private final Cache<CacheKey, String> cache;

    public QueryEmbeddingCache() {
        this(2000L, 30L);
    }

    @Autowired
    public QueryEmbeddingCache(
            @Value("${cache.query-embedding.max-size:2000}") long maxSize,
            @Value("${cache.query-embedding.ttl-minutes:30}") long ttlMinutes) {
        this.cache = Caffeine.newBuilder()
                .maximumSize(Math.max(10L, maxSize))
                .expireAfterWrite(Duration.ofMinutes(Math.max(1L, ttlMinutes)))
                .recordStats()
                .build();
    }

    /**
     * Embeds {@code rawQuery} using {@code client} and caches the serialized pgvector literal.
     * Propagates runtime exceptions from the embedding client so callers can handle fallback explicitly.
     */
    public String embedQueryVectorJson(EmbeddingClient client, String rawQuery) {
        if (client == null) {
            throw new IllegalArgumentException("EmbeddingClient must not be null");
        }
        String trimmed = rawQuery == null ? "" : rawQuery.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Query must not be blank");
        }
        String modelName = client.modelName() == null ? "" : client.modelName();
        String instruction = client.queryInstruction() == null ? "" : client.queryInstruction();
        CacheKey key = new CacheKey(modelName + "|" + instruction, normalize(trimmed));
        String cached = cache.getIfPresent(key);
        if (cached != null) {
            return cached;
        }
        List<float[]> vectors = client.embed(List.of(EmbeddingClient.queryText(client, trimmed)));
        String vectorJson = formatAndValidate(vectors);
        cache.put(key, vectorJson);
        return vectorJson;
    }

    /**
     * Best-effort variant that returns {@link Optional#empty()} when no embedding client is configured
     * or the provider fails, allowing lexical-only degradation.
     */
    public Optional<String> embedQueryVectorJsonSafe(Optional<EmbeddingClient> clientOpt, String rawQuery) {
        if (clientOpt == null || clientOpt.isEmpty() || rawQuery == null || rawQuery.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(embedQueryVectorJson(clientOpt.get(), rawQuery));
        } catch (RuntimeException exception) {
            log.debug("Query embedding cache miss degraded cleanly: {}", exception.getMessage());
            return Optional.empty();
        }
    }

    public CacheStats stats() {
        return cache.stats();
    }

    public void invalidateAll() {
        cache.invalidateAll();
    }

    static String normalize(String text) {
        String nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC);
        return WHITESPACE.matcher(nfkc.trim()).replaceAll(" ").toLowerCase(Locale.ROOT);
    }

    static String formatAndValidate(List<float[]> vectors) {
        if (vectors == null || vectors.size() != 1 || vectors.getFirst() == null
                || vectors.getFirst().length != VECTOR_DIMENSIONS) {
            throw new IllegalStateException("Expected one 1536-dimensional query embedding");
        }
        float[] vector = vectors.getFirst();
        boolean nonzero = false;
        StringBuilder sb = new StringBuilder(vector.length * 10).append('[');
        for (int i = 0; i < vector.length; i++) {
            float value = vector[i];
            if (!Float.isFinite(value)) {
                throw new IllegalStateException("Query embedding must contain only finite values");
            }
            nonzero |= value != 0f;
            if (i > 0) {
                sb.append(',');
            }
            sb.append(value);
        }
        if (!nonzero) {
            throw new IllegalStateException("Query embedding must be nonzero for cosine retrieval");
        }
        return sb.append(']').toString();
    }
}
