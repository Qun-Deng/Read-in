package com.readingagent.modules.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.stats.CacheStats;
import com.readingagent.modules.pipeline.chunk.entity.BookChunk;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper.SpineChunkPositionRow;
import java.text.Normalizer;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * L3 hot-read cache for immutable book chapter chunks and L4 deterministic cache for
 * spoiler-safe entity first-mention lookups. Explicitly evicted on book deletion or re-indexing.
 */
@Service
public class ChapterChunkCache {

    public record ChapterKey(long userId, long bookId, int spineIndex) {
    }

    public record FirstMentionKey(
            long userId,
            long bookId,
            Integer maxChunkIndex,
            String normalizedTerm,
            int earliestLimit,
            int recentLimit) {
    }

    private final Cache<ChapterKey, List<BookChunk>> chapterChunks;
    private final Cache<FirstMentionKey, List<BookChunk>> firstMentions;

    public ChapterChunkCache() {
        this(500L, 30L, 1000L, 15L);
    }

    @Autowired
    public ChapterChunkCache(
            @Value("${cache.chapter-chunks.max-size:500}") long chapterMaxSize,
            @Value("${cache.chapter-chunks.ttl-minutes:30}") long chapterTtlMinutes,
            @Value("${cache.first-mention.max-size:1000}") long firstMentionMaxSize,
            @Value("${cache.first-mention.ttl-minutes:15}") long firstMentionTtlMinutes) {
        this.chapterChunks = Caffeine.newBuilder()
                .maximumSize(Math.max(10L, chapterMaxSize))
                .expireAfterWrite(Duration.ofMinutes(Math.max(1L, chapterTtlMinutes)))
                .recordStats()
                .build();
        this.firstMentions = Caffeine.newBuilder()
                .maximumSize(Math.max(10L, firstMentionMaxSize))
                .expireAfterWrite(Duration.ofMinutes(Math.max(1L, firstMentionTtlMinutes)))
                .recordStats()
                .build();
    }

    /**
     * Loads and caches all chunks in a chapter (full spine), then applies any {@code maxChunkIndex}
     * spoiler boundary in memory so one cache entry serves every reading position within the chapter.
     */
    public List<BookChunk> getChapterChunks(
            long userId,
            long bookId,
            int spineIndex,
            Integer maxChunkIndex,
            Supplier<List<BookChunk>> fullChapterLoader) {
        ChapterKey key = new ChapterKey(userId, bookId, spineIndex);
        List<BookChunk> cached = chapterChunks.getIfPresent(key);
        if (cached == null) {
            List<BookChunk> loaded = fullChapterLoader.get();
            cached = loaded == null ? List.of() : List.copyOf(loaded);
            if (!cached.isEmpty()) {
                chapterChunks.put(key, cached);
            }
        }
        if (maxChunkIndex == null) {
            return cached;
        }
        return cached.stream()
                .filter(chunk -> chunk.getChunkIndex() != null && chunk.getChunkIndex() <= maxChunkIndex)
                .toList();
    }

    /**
     * Reuses the same cached chapter chunks for {@code ReadingPositionResolver} anchor/fraction matching.
     */
    public List<SpineChunkPositionRow> getSpinePositionRows(
            long userId,
            long bookId,
            int spineIndex,
            Supplier<List<BookChunk>> fullChapterLoader) {
        List<BookChunk> chunks = getChapterChunks(userId, bookId, spineIndex, null, fullChapterLoader);
        return chunks.stream()
                .map(chunk -> new SpineChunkPositionRow(chunk.getChunkIndex(), chunk.getContent()))
                .toList();
    }

    /**
     * L4 cache for deterministic spoiler-safe entity first-mention lookups.
     */
    public List<BookChunk> getFirstMentions(
            long userId,
            long bookId,
            String term,
            Integer maxChunkIndex,
            int earliestLimit,
            int recentLimit,
            Supplier<List<BookChunk>> loader) {
        FirstMentionKey key = new FirstMentionKey(
                userId, bookId, maxChunkIndex, normalizeTerm(term), earliestLimit, recentLimit);
        List<BookChunk> cached = firstMentions.getIfPresent(key);
        if (cached != null) {
            return cached;
        }
        List<BookChunk> loaded = loader.get();
        List<BookChunk> immutable = loaded == null ? List.of() : List.copyOf(loaded);
        firstMentions.put(key, immutable);
        return immutable;
    }

    public void evictBook(long userId, long bookId) {
        chapterChunks.asMap().keySet().removeIf(k -> k.userId() == userId && k.bookId() == bookId);
        firstMentions.asMap().keySet().removeIf(k -> k.userId() == userId && k.bookId() == bookId);
    }

    public void evictUser(long userId) {
        chapterChunks.asMap().keySet().removeIf(k -> k.userId() == userId);
        firstMentions.asMap().keySet().removeIf(k -> k.userId() == userId);
    }

    public void invalidateAll() {
        chapterChunks.invalidateAll();
        firstMentions.invalidateAll();
    }

    public CacheStats chapterStats() {
        return chapterChunks.stats();
    }

    public CacheStats firstMentionStats() {
        return firstMentions.stats();
    }

    private static String normalizeTerm(String term) {
        if (term == null) {
            return "";
        }
        return Normalizer.normalize(term.trim(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }
}
