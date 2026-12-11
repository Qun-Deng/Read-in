package com.readingagent.modules.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.stats.CacheStats;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * L3 versioned cache for per-user knowledge-graph subgraphs and query projections.
 * Any write to concepts, links, communities, sources or owned books bumps the reader's
 * monotonic {@code graphVersion}, instantly invalidating stale projections without scanning keys.
 */
@Service
public class GraphVersionCache {

    public record VersionedKey(long userId, long version, String namespace, String targetKey) {
    }

    private final ConcurrentHashMap<Long, AtomicLong> versions = new ConcurrentHashMap<>();
    private final Cache<VersionedKey, Object> cache;

    public GraphVersionCache() {
        this(200L, 15L);
    }

    @Autowired
    public GraphVersionCache(
            @Value("${cache.graph-subgraph.max-size:200}") long maxSize,
            @Value("${cache.graph-subgraph.ttl-minutes:15}") long ttlMinutes) {
        this.cache = Caffeine.newBuilder()
                .maximumSize(Math.max(10L, maxSize))
                .expireAfterWrite(Duration.ofMinutes(Math.max(1L, ttlMinutes)))
                .recordStats()
                .build();
    }

    public long currentVersion(long userId) {
        AtomicLong counter = versions.get(userId);
        return counter == null ? 0L : counter.get();
    }

    /**
     * Bumps the user's graph version so subsequent reads observe a fresh cache namespace.
     */
    public long bump(long userId) {
        return versions.computeIfAbsent(userId, ignored -> new AtomicLong(0L)).incrementAndGet();
    }

    @SuppressWarnings("unchecked")
    public <T> T getOrLoad(long userId, String namespace, String targetKey, Supplier<T> loader) {
        long version = currentVersion(userId);
        VersionedKey key = new VersionedKey(userId, version, namespace, targetKey);
        Object cached = cache.getIfPresent(key);
        if (cached != null) {
            return (T) cached;
        }
        T loaded = loader.get();
        if (loaded != null) {
            cache.put(key, loaded);
        }
        return loaded;
    }

    public CacheStats stats() {
        return cache.stats();
    }

    public void invalidateAll() {
        cache.invalidateAll();
        versions.clear();
    }
}
