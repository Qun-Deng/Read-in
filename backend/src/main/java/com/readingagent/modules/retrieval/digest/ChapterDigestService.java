package com.readingagent.modules.retrieval.digest;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.pipeline.parser.SectionRole;
import com.readingagent.modules.retrieval.digest.ChapterDigestGenerator.ChapterSource;
import com.readingagent.modules.retrieval.digest.ChapterDigestGenerator.GeneratedDigest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Lazy on-demand L1 chapter digest service backed by {@code book_chapter_digests}.
 * Chapters are never summarized at upload time; digests are generated on first access in compact
 * batches and cached permanently by SHA-256 {@code content_hash}.
 */
@Service
public class ChapterDigestService {
    private static final int DEFAULT_BATCH_MAX_CHARS = 8000;
    private static final int DEFAULT_BATCH_MAX_CHAPTERS = 4;

    private final JdbcTemplate jdbc;
    private final ChapterDigestRepository repository;
    private final ChapterDigestGenerator generator;
    private final int batchMaxChars;
    private final int batchMaxChapters;
    private final java.util.concurrent.Semaphore warming = new java.util.concurrent.Semaphore(1);
    @Value("${retrieval.digest.background-warmup:false}")
    private boolean backgroundWarmup;

    public ChapterDigestService(
            JdbcTemplate jdbc,
            ChapterDigestRepository repository,
            ChapterDigestGenerator generator) {
        this(jdbc, repository, generator, DEFAULT_BATCH_MAX_CHARS, DEFAULT_BATCH_MAX_CHAPTERS);
    }

    @Autowired
    public ChapterDigestService(
            JdbcTemplate jdbc,
            ChapterDigestRepository repository,
            ChapterDigestGenerator generator,
            @Value("${retrieval.digest.batch-max-chars:8000}") int batchMaxChars,
            @Value("${retrieval.digest.batch-max-chapters:4}") int batchMaxChapters) {
        this.jdbc = jdbc;
        this.repository = repository;
        this.generator = generator;
        this.batchMaxChars = Math.max(1000, batchMaxChars);
        this.batchMaxChapters = Math.max(1, batchMaxChapters);
    }

    /**
     * Returns spoiler-safe chapter digests up to {@code maxSpineIndex} (or the whole book when null)
     * for the current authenticated reader.
     */
    public List<ChapterDigestVO> listOrGenerateUpToSpine(Long bookId, Integer maxSpineIndex) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return listOrGenerateUpToSpine(userId, bookId, maxSpineIndex, maxSpineIndex != null);
    }

    /**
     * Returns chapter digests for {@code (userId, bookId)} up to {@code maxSpineIndex}.
     * When {@code excludeNonBodyWhenBounded} is true and {@code maxSpineIndex != null}, front/back
     * matter chapters are excluded even at the last completed spine.
     */
    public List<ChapterDigestVO> listOrGenerateUpToSpine(
            long userId,
            Long bookId,
            Integer maxSpineIndex,
            boolean excludeNonBodyWhenBounded) {
        return resolve(userId, bookId, maxSpineIndex, excludeNonBodyWhenBounded, false);
    }

    /** Interactive outlines only consume cached or locally extracted text. */
    public List<ChapterDigestVO> onlineOutline(long userId, Long bookId, Integer maxSpineIndex, boolean bodyOnly) {
        return resolve(userId, bookId, maxSpineIndex, bodyOnly, true);
    }

    private List<ChapterDigestVO> resolve(long userId, Long bookId, Integer maxSpineIndex,
                                          boolean excludeNonBodyWhenBounded, boolean online) {
        if (bookId == null || bookId <= 0) {
            throw new BusinessException(404, "书籍不存在");
        }
        String bookTitle = requireOwnedBookTitle(userId, bookId);
        requireReadyIndex(userId, bookId);

        List<ChapterSource> chapters = loadChapterSources(userId, bookId, maxSpineIndex, excludeNonBodyWhenBounded);
        if (chapters.isEmpty()) {
            return List.of();
        }

        Map<Integer, String> contentHashes = new LinkedHashMap<>();
        for (ChapterSource chapter : chapters) {
            contentHashes.put(chapter.spineIndex(), computeContentHash(chapter));
        }

        Map<Integer, ChapterDigestVO> existingBySpine = new LinkedHashMap<>();
        for (ChapterDigestVO stored : repository.findByBookUpToSpine(userId, bookId, maxSpineIndex)) {
            existingBySpine.put(stored.spineIndex(), stored);
        }

        List<ChapterSource> toGenerate = new ArrayList<>();
        Map<Integer, ChapterDigestVO> resolved = new TreeMap<>();
        for (ChapterSource chapter : chapters) {
            String currentHash = contentHashes.get(chapter.spineIndex());
            ChapterDigestVO stored = existingBySpine.get(chapter.spineIndex());
            if (stored != null && currentHash.equals(stored.contentHash())) {
                resolved.put(chapter.spineIndex(), stored);
            } else {
                toGenerate.add(chapter);
            }
        }

        if (online && !toGenerate.isEmpty()) {
            for (var chapter : toGenerate) {
                var local = SpringAiChapterDigestGenerator.deterministicDigest(chapter);
                resolved.put(chapter.spineIndex(), new ChapterDigestVO(bookId, chapter.spineIndex(),
                        chapter.chapterTitle(), chapter.sectionRole(), contentHashes.get(chapter.spineIndex()),
                        local.summary(), local.keyEntities(), chapter.charCount()));
            }
            // No queue of full books, no implicit paid warmup and no inherited interactive turn.
            if (backgroundWarmup && warming.tryAcquire()) {
                var batch = partitionBatches(toGenerate).getFirst();
                Thread.startVirtualThread(() -> {
                    try {
                        UserContext.runAs(userId, () -> generate(userId, bookId, bookTitle, batch, contentHashes));
                    } finally {
                        warming.release();
                    }
                });
            }
        } else if (!toGenerate.isEmpty()) {
            for (var digest : generate(userId, bookId, bookTitle, toGenerate, contentHashes)) {
                resolved.put(digest.spineIndex(), digest);
            }
        }
        return List.copyOf(resolved.values());
    }

    private List<ChapterDigestVO> generate(long userId, Long bookId, String bookTitle,
                                            List<ChapterSource> toGenerate, Map<Integer, String> contentHashes) {
        List<ChapterDigestVO> newlyGenerated = new ArrayList<>(toGenerate.size());
        for (List<ChapterSource> batch : partitionBatches(toGenerate)) {
            Map<Integer, GeneratedDigest> generated = generator.generateBatch(bookTitle, batch);
            for (ChapterSource chapter : batch) {
                GeneratedDigest digest = generated == null ? null : generated.get(chapter.spineIndex());
                if (digest == null || digest.summary() == null || digest.summary().isBlank()) {
                    digest = SpringAiChapterDigestGenerator.deterministicDigest(chapter);
                }
                ChapterDigestVO vo = new ChapterDigestVO(
                        bookId,
                        chapter.spineIndex(),
                        chapter.chapterTitle(),
                        chapter.sectionRole(),
                        contentHashes.get(chapter.spineIndex()),
                        digest.summary().strip(),
                        digest.keyEntities() == null ? List.of() : List.copyOf(digest.keyEntities()),
                        chapter.charCount());
                newlyGenerated.add(vo);
            }
        }
        repository.upsertAll(userId, bookId, newlyGenerated);
        return newlyGenerated;
    }

    List<List<ChapterSource>> partitionBatches(List<ChapterSource> chapters) {
        List<List<ChapterSource>> batches = new ArrayList<>();
        List<ChapterSource> current = new ArrayList<>();
        int currentChars = 0;
        for (ChapterSource chapter : chapters) {
            int effectiveChars = Math.min(chapter.charCount(), 3000);
            boolean overflow = !current.isEmpty()
                    && (current.size() >= batchMaxChapters || currentChars + effectiveChars > batchMaxChars);
            if (overflow) {
                batches.add(List.copyOf(current));
                current = new ArrayList<>();
                currentChars = 0;
            }
            current.add(chapter);
            currentChars += effectiveChars;
        }
        if (!current.isEmpty()) {
            batches.add(List.copyOf(current));
        }
        return batches;
    }

    static String computeContentHash(ChapterSource chapter) {
        String payload = (chapter.chapterTitle() == null ? "" : chapter.chapterTitle())
                + "\n" + chapter.sectionRole().name()
                + "\n" + (chapter.content() == null ? "" : chapter.content());
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to hash chapter content", exception);
        }
    }

    private String requireOwnedBookTitle(long userId, long bookId) {
        List<String> titles = jdbc.queryForList(
                "SELECT title FROM books WHERE id = ? AND user_id = ?", String.class, bookId, userId);
        if (titles.isEmpty()) {
            throw new BusinessException(404, "书籍不存在");
        }
        return titles.getFirst();
    }

    private void requireReadyIndex(long userId, long bookId) {
        List<String> statuses = jdbc.queryForList(
                "SELECT status FROM parse_jobs WHERE user_id = ? AND book_id = ?", String.class, userId, bookId);
        if (statuses.isEmpty() || !"READY".equals(statuses.getFirst())) {
            throw new BusinessException(409, "Book index is not ready");
        }
    }

    private List<ChapterSource> loadChapterSources(
            long userId,
            long bookId,
            Integer maxSpineIndex,
            boolean excludeNonBodyWhenBounded) {
        record RawRow(int spineIndex, String chapterTitle, SectionRole sectionRole, String content) {
        }
        String sql = maxSpineIndex == null
                ? """
                  SELECT (c.anchor_json ->> 'spineIndex')::INTEGER AS spine_index,
                         c.chapter_title, c.section_role, c.content
                  FROM book_chunks c
                  JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
                  WHERE c.user_id = ? AND c.book_id = ?
                    AND j.status = 'READY' AND c.embedding_model = j.embedding_model
                    AND (c.anchor_json ->> 'spineIndex') ~ '^[0-9]+$'
                    AND (c.anchor_json ->> 'spineIndex')::INTEGER >= 1
                  ORDER BY spine_index ASC, c.chunk_index ASC
                  """
                : """
                  SELECT (c.anchor_json ->> 'spineIndex')::INTEGER AS spine_index,
                         c.chapter_title, c.section_role, c.content
                  FROM book_chunks c
                  JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
                  WHERE c.user_id = ? AND c.book_id = ?
                    AND j.status = 'READY' AND c.embedding_model = j.embedding_model
                    AND (c.anchor_json ->> 'spineIndex') ~ '^[0-9]+$'
                    AND (c.anchor_json ->> 'spineIndex')::INTEGER BETWEEN 1 AND ?
                  ORDER BY spine_index ASC, c.chunk_index ASC
                  """;

        List<RawRow> rows = maxSpineIndex == null
                ? jdbc.query(sql, (rs, i) -> new RawRow(
                        rs.getInt("spine_index"),
                        rs.getString("chapter_title"),
                        parseRole(rs.getString("section_role")),
                        rs.getString("content")), userId, bookId)
                : jdbc.query(sql, (rs, i) -> new RawRow(
                        rs.getInt("spine_index"),
                        rs.getString("chapter_title"),
                        parseRole(rs.getString("section_role")),
                        rs.getString("content")), userId, bookId, maxSpineIndex);

        Map<Integer, StringBuilder> contents = new LinkedHashMap<>();
        Map<Integer, String> titles = new LinkedHashMap<>();
        Map<Integer, SectionRole> roles = new LinkedHashMap<>();
        for (RawRow row : rows) {
            contents.computeIfAbsent(row.spineIndex(), ignored -> new StringBuilder());
            StringBuilder sb = contents.get(row.spineIndex());
            if (!sb.isEmpty()) {
                sb.append("\n\n");
            }
            if (row.content() != null) {
                sb.append(row.content());
            }
            titles.putIfAbsent(row.spineIndex(), row.chapterTitle());
            roles.putIfAbsent(row.spineIndex(), row.sectionRole());
        }

        List<ChapterSource> result = new ArrayList<>(contents.size());
        for (Map.Entry<Integer, StringBuilder> entry : contents.entrySet()) {
            int spine = entry.getKey();
            SectionRole role = roles.getOrDefault(spine, SectionRole.BODY);
            if (excludeNonBodyWhenBounded && maxSpineIndex != null
                    && role != SectionRole.BODY) {
                continue;
            }
            String text = entry.getValue().toString();
            result.add(new ChapterSource(spine, titles.get(spine), role, text, text.length()));
        }
        return result;
    }

    private static SectionRole parseRole(String value) {
        if (value == null || value.isBlank()) {
            return SectionRole.BODY;
        }
        try {
            return SectionRole.valueOf(value);
        } catch (IllegalArgumentException exception) {
            return SectionRole.BODY;
        }
    }
}
