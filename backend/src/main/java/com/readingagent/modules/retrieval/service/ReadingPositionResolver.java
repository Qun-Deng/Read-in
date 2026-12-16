package com.readingagent.modules.retrieval.service;

import com.readingagent.modules.cache.ChapterChunkCache;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper.SpineChunkPositionRow;
import com.readingagent.modules.reading.mapper.ReadingProgressMapper;
import com.readingagent.modules.reading.model.entity.ReadingProgress;
import com.readingagent.modules.retrieval.model.ReadingPositionQuery;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Bounds the agent by visible text. Layout percentages do not establish reading permission.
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

    /** A null chunk means no verified text. A null character limit means a completed chunk. */
    public record GuardedPosition(Integer spine, Integer chunk, Integer visibleChars) {}

    public Integer chapterStart(long userId, long bookId, GuardedPosition position) {
        if (position.spine() == null || position.chunk() == null || position.visibleChars() == null) return null;
        return chunkMapper.chapterStart(userId, bookId, position.spine(), position.chunk());
    }

    public GuardedPosition resolveGuarded(long userId, ReadingPositionQuery query) {
        Integer spine = resolveSpineIndex(userId, query);
        if (spine == null || spine < 1) return new GuardedPosition(null, null, null);
        Integer cap = query.explicitMaxChunkIndex();
        String anchor = query.anchorExcerpt();
        if (anchor != null) {
            // A repeated footer can match several chunks. Prefer a full matching anchor;
            // equal matches keep the earliest position and the client cap can only narrow it.
            String compact = WHITESPACE.matcher(anchor).replaceAll("");
            if (compact.length() >= MIN_ANCHOR_CHARS) {
                var rows = positions(userId, query.bookId(), spine);
                int length = compact.codePointCount(0, compact.length());
                for (int size : new int[]{Math.min(length, 96), BOUNDARY_PROBE_CHARS}) {
                    String tail = compact.substring(compact.offsetByCodePoints(0, length - size));
                    var end = Pattern.compile(tail.codePoints().mapToObj(Character::toString)
                            .map(Pattern::quote).collect(java.util.stream.Collectors.joining("\\s*+")));
                    for (var row : rows) {
                        var match = end.matcher(row.content());
                        if (match.find()) {
                            if (cap != null && cap < row.chunkIndex()) {
                                return new GuardedPosition(spine, cap < 0 ? null : cap, null);
                            }
                            return new GuardedPosition(spine, row.chunkIndex(), match.end());
                        }
                    }
                    if (size <= BOUNDARY_PROBE_CHARS) break;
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
}
