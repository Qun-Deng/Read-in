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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import com.readingagent.common.security.UserContext;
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
    private final Cache<String, Boolean> unavailableModels;
    private record Flight(Long reader,CacheKey key) {}
    private final ConcurrentHashMap<Flight,CompletableFuture<String>> inFlight=new ConcurrentHashMap<>();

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
        this.unavailableModels = Caffeine.newBuilder()
                .maximumSize(32L)
                .expireAfterWrite(Duration.ofMinutes(10L))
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
        return embedQueries(client,List.of(trimmed)).getFirst();
    }

    /** One provider request for all distinct cache misses, in input order. */
    public List<String> embedQueries(EmbeddingClient client, List<String> queries) {
        if (queries.isEmpty() || queries.size() > 6) throw new IllegalArgumentException("Invalid query count");
        String namespace = java.util.Objects.toString(client.modelName(),"") + "|"
                + java.util.Objects.toString(client.queryInstruction(),"");
        var keys = new ArrayList<CacheKey>();
        var distinct=new LinkedHashMap<CacheKey,String>();
        for (String query : queries) {
            if (query == null || query.isBlank()) throw new IllegalArgumentException("Empty query");
            var key = new CacheKey(namespace, normalize(query));
            keys.add(key);
            distinct.putIfAbsent(key,query.trim());
        }
        Long reader=UserContext.getUserId();
        var pending=new LinkedHashMap<CacheKey,CompletableFuture<String>>();
        var owned=new LinkedHashMap<Flight,CompletableFuture<String>>();
        try {
            for (var key:distinct.keySet()) {
                String cached=cache.getIfPresent(key);
                if (cached!=null) {
                    pending.put(key,CompletableFuture.completedFuture(cached));
                    continue;
                }
                var flight=new Flight(reader,key);
                var created=new CompletableFuture<String>();
                var existing=inFlight.putIfAbsent(flight,created);
                pending.put(key,existing==null?created:existing);
                if (existing==null) owned.put(flight,created);
            }
            // Finish every key we own before joining any other batch, even if two
            // concurrent batches requested the same keys in opposite order.
            var missing=new ArrayList<CacheKey>();
            owned.forEach((flight,future)->{
                String cached=cache.asMap().get(flight.key());
                if (cached==null) missing.add(flight.key());
                else future.complete(cached);
            });
            if (!missing.isEmpty()) {
                var vectors=client.embed(missing.stream().map(k->EmbeddingClient.queryText(client,distinct.get(k))).toList());
                if (vectors==null || vectors.size()!=missing.size()) throw new IllegalStateException("Embedding count mismatch");
                var validated=vectors.stream().map(v->formatAndValidate(java.util.Collections.singletonList(v))).toList();
                for (int i=0;i<missing.size();i++) {
                    cache.put(missing.get(i),validated.get(i));
                    pending.get(missing.get(i)).complete(validated.get(i));
                }
            }
        } catch (RuntimeException | Error failure) {
            owned.values().forEach(f->f.completeExceptionally(failure));
            throw failure;
        } finally {
            owned.forEach(inFlight::remove);
        }
        try {
            var result=new ArrayList<String>();
            for (var key:keys) result.add(pending.get(key).get());
            return List.copyOf(result);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new java.util.concurrent.CancellationException("Embedding wait interrupted");
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException cause) throw cause;
            throw new IllegalStateException("Embedding batch failed",failed.getCause());
        }
    }

    /**
     * Best-effort variant that returns {@link Optional#empty()} when no embedding client is configured
     * or the provider fails, allowing lexical-only degradation.
     */
    public Optional<String> embedQueryVectorJsonSafe(Optional<EmbeddingClient> clientOpt, String rawQuery) {
        if (clientOpt == null || clientOpt.isEmpty() || rawQuery == null || rawQuery.isBlank()) {
            return Optional.empty();
        }
        EmbeddingClient client = clientOpt.get();
        String modelKey = client.modelName() == null ? "" : client.modelName();
        if (Boolean.TRUE.equals(unavailableModels.getIfPresent(modelKey))) {
            return Optional.empty();
        }
        try {
            return Optional.of(embedQueryVectorJson(client, rawQuery));
        } catch (RuntimeException exception) {
            if (isPermanentEmbeddingUnavailable(exception)) {
                unavailableModels.put(modelKey, Boolean.TRUE);
                log.info("Embedding endpoint unavailable for model '{}'; silencing query embedding calls for 10m",
                        modelKey);
            } else {
                log.debug("Query embedding cache miss degraded cleanly: {}", exception.getMessage());
            }
            return Optional.empty();
        }
    }

    private static boolean isPermanentEmbeddingUnavailable(Throwable exception) {
        String message = exception.getMessage();
        if (message == null) {
            return false;
        }
        String lower = message.toLowerCase(Locale.ROOT);
        return lower.contains("404")
                || lower.contains("not_found")
                || lower.contains("not found")
                || lower.contains("not configured")
                || lower.contains("not supported");
    }

    public CacheStats stats() {
        return cache.stats();
    }

    public void invalidateAll() {
        cache.invalidateAll();
        unavailableModels.invalidateAll();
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
