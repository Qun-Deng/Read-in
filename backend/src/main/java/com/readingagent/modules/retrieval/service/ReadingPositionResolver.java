package com.readingagent.modules.retrieval.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.cache.ChapterChunkCache;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper.SpineChunkPositionRow;
import com.readingagent.modules.reading.mapper.ReadingProgressMapper;
import com.readingagent.modules.reading.model.entity.ReadingProgress;
import com.readingagent.modules.retrieval.model.ReadingPositionQuery;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Maps a reader's in-book position (spine index + optional visible anchor excerpt or chapter fraction)
 * into an inclusive {@code maxChunkIndex} boundary for physical SQL spoiler protection.
 */
@Service
public class ReadingPositionResolver {
    private static final int BOUNDARY_PROBE_CHARS = 24;
    private static final int MIN_ANCHOR_CHARS = 4;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private final BookChunkMapper chunkMapper;
    private final ReadingProgressMapper progressMapper;
    private final ChapterChunkCache chapterChunkCache;

    public ReadingPositionResolver(BookChunkMapper chunkMapper, ReadingProgressMapper progressMapper) {
        this(chunkMapper, progressMapper, Optional.empty());
    }

    @Autowired
    public ReadingPositionResolver(
            BookChunkMapper chunkMapper,
            ReadingProgressMapper progressMapper,
            Optional<ChapterChunkCache> chapterChunkCache) {
        this.chunkMapper = chunkMapper;
        this.progressMapper = progressMapper;
        this.chapterChunkCache = chapterChunkCache == null ? null : chapterChunkCache.orElse(null);
    }

    public Integer resolveMaxChunkIndex(ReadingPositionQuery query) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return resolveMaxChunkIndex(userId, query);
    }

    public Integer resolveMaxChunkIndex(long userId, ReadingPositionQuery query) {
        if (query == null || !query.spoilerGuard() || query.bookId() == null) {
            return null;
        }
        if (query.explicitMaxChunkIndex() != null) {
            return Math.max(0, query.explicitMaxChunkIndex());
        }
        Integer resolvedSpine = resolveSpineIndex(userId, query);
        if (resolvedSpine == null || resolvedSpine < 1) {
            return null;
        }

        List<SpineChunkPositionRow> spineChunks = positions(userId, query.bookId(), resolvedSpine);
        if (spineChunks == null || spineChunks.isEmpty()) {
            return chunkMapper.findMaxChunkIndexUpToSpine(userId, query.bookId(), resolvedSpine);
        }

        Integer byAnchor = matchByAnchorExcerpt(spineChunks, query.anchorExcerpt());
        if (byAnchor != null) {
            return byAnchor;
        }

        Integer byFraction = matchByChapterFraction(spineChunks, query.chapterFraction());
        if (byFraction != null) {
            return byFraction;
        }

        return spineChunks.getLast().chunkIndex();
    }

    /** A null chunk means no verified text. A null character limit means a completed chunk. */
    public record GuardedPosition(Integer spine, Integer chunk, Integer visibleChars) {}

    public GuardedPosition resolveGuarded(long userId, ReadingPositionQuery query) {
        Integer spine = resolveSpineIndex(userId, query);
        if (spine == null || spine < 1) return new GuardedPosition(null, null, null);
        Integer cap = query.explicitMaxChunkIndex();
        String anchor = query.anchorExcerpt();
        if (anchor != null) {
            // Match the end of the visible prefix, never a later duplicate. Preserve raw offsets
            // even when EPUB whitespace differs from the text in the index.
            String compact = WHITESPACE.matcher(anchor).replaceAll("");
            if (compact.length() >= MIN_ANCHOR_CHARS) {
                String tail = compact.substring(Math.max(0, compact.length() - BOUNDARY_PROBE_CHARS));
                var end = Pattern.compile(tail.codePoints().mapToObj(Character::toString)
                        .map(Pattern::quote).collect(java.util.stream.Collectors.joining("\\s*")));
                for (var row : positions(userId, query.bookId(), spine)) {
                    var match = end.matcher(row.content());
                    if (match.find()) {
                        if (cap != null && cap < row.chunkIndex()) {
                            return new GuardedPosition(spine, cap < 0 ? null : cap, null);
                        }
                        return new GuardedPosition(spine, row.chunkIndex(), match.end());
                    }
                }
            }
        }
        // A chapter fraction is an estimate, not permission to read the rest of the chapter.
        Integer prior = spine > 1 ? chunkMapper.findMaxChunkIndexUpToSpine(userId, query.bookId(), spine - 1) : null;
        if (prior != null && cap != null) prior = Math.min(prior, cap);
        return new GuardedPosition(spine, prior != null && prior < 0 ? null : prior, null);
    }

    private List<SpineChunkPositionRow> positions(long userId, Long bookId, int spine) {
        return chapterChunkCache != null
                ? chapterChunkCache.getSpinePositionRows(userId, bookId, spine,
                        () -> chunkMapper.findChapterChunks(userId, bookId, spine, null))
                : chunkMapper.findSpineChunksForPosition(userId, bookId, spine);
    }

    private Integer resolveSpineIndex(long userId, ReadingPositionQuery query) {
        if (query.spineIndex() != null && query.spineIndex() >= 1) {
            return query.spineIndex();
        }
        if (progressMapper == null) {
            return null;
        }
        ReadingProgress progress = progressMapper.selectOwned(userId, query.bookId());
        return progress == null ? null : progress.getSpineIndex();
    }

    private Integer matchByAnchorExcerpt(List<SpineChunkPositionRow> spineChunks, String anchorExcerpt) {
        String normalizedAnchor = normalize(anchorExcerpt);
        if (normalizedAnchor.length() < MIN_ANCHOR_CHARS) {
            return null;
        }
        Integer exact = lastChunkContaining(spineChunks, normalizedAnchor);
        if (exact != null) {
            return exact;
        }
        if (normalizedAnchor.length() > BOUNDARY_PROBE_CHARS) {
            String tailProbe = normalizedAnchor.substring(normalizedAnchor.length() - BOUNDARY_PROBE_CHARS);
            Integer byTail = lastChunkContaining(spineChunks, tailProbe);
            if (byTail != null) {
                return byTail;
            }
            String headProbe = normalizedAnchor.substring(0, BOUNDARY_PROBE_CHARS);
            return lastChunkContaining(spineChunks, headProbe);
        }
        return null;
    }

    private Integer lastChunkContaining(List<SpineChunkPositionRow> spineChunks, String normalizedNeedle) {
        Integer matched = null;
        for (SpineChunkPositionRow chunk : spineChunks) {
            if (normalize(chunk.content()).contains(normalizedNeedle)) {
                matched = chunk.chunkIndex();
            }
        }
        return matched;
    }

    private Integer matchByChapterFraction(List<SpineChunkPositionRow> spineChunks, Double chapterFraction) {
        if (chapterFraction == null || !Double.isFinite(chapterFraction)) {
            return null;
        }
        double clamped = Math.max(0.0, Math.min(1.0, chapterFraction));
        if (clamped <= 0.0) {
            return spineChunks.getFirst().chunkIndex();
        }
        if (clamped >= 1.0) {
            return spineChunks.getLast().chunkIndex();
        }
        long totalChars = 0;
        for (SpineChunkPositionRow chunk : spineChunks) {
            totalChars += chunk.content() == null ? 0 : chunk.content().length();
        }
        if (totalChars <= 0) {
            int idx = Math.min(spineChunks.size() - 1, (int) Math.floor(clamped * spineChunks.size()));
            return spineChunks.get(idx).chunkIndex();
        }
        long targetOffset = Math.max(1L, Math.round(totalChars * clamped));
        long cumulative = 0;
        for (SpineChunkPositionRow chunk : spineChunks) {
            cumulative += chunk.content() == null ? 0 : chunk.content().length();
            if (cumulative >= targetOffset) {
                return chunk.chunkIndex();
            }
        }
        return spineChunks.getLast().chunkIndex();
    }

    static String normalize(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC);
        return WHITESPACE.matcher(nfkc).replaceAll("").toLowerCase(Locale.ROOT);
    }
}
