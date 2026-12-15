package com.readingagent.modules.assistant.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.note.model.NoteColor;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.assistant.model.ToolResult;
import com.readingagent.modules.cache.QueryEmbeddingCache;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.retrieval.service.LexicalSearchCapability;
import com.readingagent.modules.retrieval.service.PgroongaQuerySanitizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Searches the reader's highlights, annotations and reflections across their entire library
 * (without a recency row cap) by fusing PostgreSQL pg_trgm / literal lexical recall with
 * knowledge-concept vector recall via Reciprocal Rank Fusion (RRF).
 */
@Component
public class LibraryNoteSearchTool implements ReadOnlyAgentTool<LibraryNoteSearchTool.Input, ToolResult> {
    private static final Logger log = LoggerFactory.getLogger(LibraryNoteSearchTool.class);
    static final int LEXICAL_POOL = 60;
    static final int SEMANTIC_POOL = 30;
    static final int FALLBACK_RECENT_NOTES = 120;
    static final int FALLBACK_RECENT_REFLECTIONS = 60;
    static final double MIN_TEXT_SCORE = 0.2;
    static final double MIN_TRGM_SCORE = 0.15;
    static final double MIN_CONCEPT_SIMILARITY = 0.45;
    static final double RRF_K = 60.0;
    private static final int VECTOR_DIMENSIONS = 1536;

    public record Input(String query, int limit) {
    }

    private record LexicalHit(EvidenceItem item, double score, boolean literalMatch) {
    }

    private record SemanticHit(EvidenceItem item, double similarity) {
    }

    private final JdbcTemplate jdbc;
    private final Optional<EmbeddingClient> embeddingClient;
    private final ObjectMapper objectMapper;
    private final LexicalSearchCapability lexicalCapability;
    private final QueryEmbeddingCache queryEmbeddingCache;

    public LibraryNoteSearchTool(JdbcTemplate jdbc) {
        this(jdbc, Optional.empty(), new ObjectMapper(), Optional.empty(), Optional.empty());
    }

    public LibraryNoteSearchTool(
            JdbcTemplate jdbc,
            Optional<EmbeddingClient> embeddingClient,
            ObjectMapper objectMapper) {
        this(jdbc, embeddingClient, objectMapper, Optional.empty(), Optional.empty());
    }

    public LibraryNoteSearchTool(
            JdbcTemplate jdbc,
            Optional<EmbeddingClient> embeddingClient,
            ObjectMapper objectMapper,
            Optional<LexicalSearchCapability> lexicalCapability) {
        this(jdbc, embeddingClient, objectMapper, lexicalCapability, Optional.empty());
    }

    @Autowired
    public LibraryNoteSearchTool(
            JdbcTemplate jdbc,
            Optional<EmbeddingClient> embeddingClient,
            ObjectMapper objectMapper,
            Optional<LexicalSearchCapability> lexicalCapability,
            Optional<QueryEmbeddingCache> queryEmbeddingCache) {
        this.jdbc = jdbc;
        this.embeddingClient = embeddingClient == null ? Optional.empty() : embeddingClient;
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
        this.lexicalCapability = lexicalCapability == null
                ? LexicalSearchCapability.fixed(false)
                : lexicalCapability.orElseGet(() -> LexicalSearchCapability.fixed(false));
        this.queryEmbeddingCache = queryEmbeddingCache == null ? null : queryEmbeddingCache.orElse(null);
    }

    @Override
    public ToolResult execute(Input input) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        if (input.query() == null || input.query().isBlank()) {
            return ToolResult.empty();
        }
        String query = input.query().strip();
        int limit = Math.max(1, Math.min(input.limit(), 10));

        List<LexicalHit> lexicalHits = searchLexicalFullLibrary(userId, query);
        List<SemanticHit> semanticHits = searchSemanticByConcepts(userId, query);

        if (lexicalHits.size() + semanticHits.size() < limit) {
            lexicalHits = mergeFallbackRecent(userId, query, lexicalHits);
        }

        List<EvidenceItem> fused = fuseRrf(lexicalHits, semanticHits, limit);
        return new ToolResult(fused, List.of());
    }

    private List<LexicalHit> searchLexicalFullLibrary(long userId, String query) {
        if (lexicalCapability.isPgroongaAvailable()) {
            String pgroongaQuery = PgroongaQuerySanitizer.toQuery(query);
            if (!pgroongaQuery.isEmpty()) {
                return searchLexicalWithPgroonga(userId, query, pgroongaQuery);
            }
        }
        return searchLexicalWithTrgm(userId, query);
    }

    private List<LexicalHit> searchLexicalWithPgroonga(long userId, String query, String pgroongaQuery) {
        String lower = query.toLowerCase(Locale.ROOT);
        String likePattern = "%" + escapeLike(lower) + "%";
        List<LexicalHit> hits = jdbc.query("""
                WITH matched_notes AS (
                    SELECT 'NOTE' AS type, n.id, n.book_id, b.title, n.chapter_title,
                           concat_ws(E'\\n', n.quote, n.content) AS text, n.cfi, NULL::INTEGER AS spine_index, n.color,
                           n.created_at,
                           (lower(COALESCE(n.quote, '')) LIKE ? ESCAPE '\\'
                             OR lower(COALESCE(n.content, '')) LIKE ? ESCAPE '\\'
                             OR lower(b.title) LIKE ? ESCAPE '\\'
                             OR lower(COALESCE(n.chapter_title, '')) LIKE ? ESCAPE '\\') AS literal_hit,
                           pgroonga_score(n.tableoid, n.ctid) AS pgroonga_score
                    FROM reading_notes n
                    JOIN books b ON b.id = n.book_id AND b.user_id = n.user_id
                    WHERE n.user_id = ?
                      AND (
                          n.quote &@~ ?
                          OR n.content &@~ ?
                          OR lower(b.title) LIKE ? ESCAPE '\\'
                          OR lower(COALESCE(n.chapter_title, '')) LIKE ? ESCAPE '\\'
                      )
                    ORDER BY literal_hit DESC, pgroonga_score DESC, n.created_at DESC
                    LIMIT ?
                ),
                matched_reflections AS (
                    SELECT 'REFLECTION' AS type, r.id, r.book_id, b.title, r.chapter_title,
                           r.content AS text, NULL::TEXT AS cfi, r.spine_index, NULL::TEXT AS color,
                           r.created_at,
                           (lower(r.content) LIKE ? ESCAPE '\\'
                             OR lower(b.title) LIKE ? ESCAPE '\\'
                             OR lower(COALESCE(r.chapter_title, '')) LIKE ? ESCAPE '\\') AS literal_hit,
                           pgroonga_score(r.tableoid, r.ctid) AS pgroonga_score
                    FROM reading_reflections r
                    JOIN books b ON b.id = r.book_id AND b.user_id = r.user_id
                    WHERE r.user_id = ?
                      AND (
                          r.content &@~ ?
                          OR lower(b.title) LIKE ? ESCAPE '\\'
                          OR lower(COALESCE(r.chapter_title, '')) LIKE ? ESCAPE '\\'
                      )
                    ORDER BY literal_hit DESC, pgroonga_score DESC, r.created_at DESC
                    LIMIT ?
                )
                SELECT type, id, book_id, title, chapter_title, text, cfi, spine_index, color, literal_hit, pgroonga_score
                FROM matched_notes
                UNION ALL
                SELECT type, id, book_id, title, chapter_title, text, cfi, spine_index, color, literal_hit, pgroonga_score
                FROM matched_reflections
                """, (rs, i) -> {
            boolean note = "NOTE".equals(rs.getString("type"));
            long id = rs.getLong("id");
            EvidenceItem item = new EvidenceItem(
                    null,
                    note ? EvidenceType.NOTE : EvidenceType.REFLECTION,
                    note ? id : null,
                    note ? null : id,
                    null,
                    rs.getLong("book_id"),
                    rs.getString("title"),
                    rs.getString("chapter_title"),
                    rs.getString("text"),
                    rs.getString("cfi"),
                    rs.getObject("spine_index", Integer.class), note ? NoteColor.valueOf(rs.getString("color")) : null);
            boolean literal = rs.getBoolean("literal_hit");
            double groonga = rs.getDouble("pgroonga_score");
            double bigram = textScore(query, item);
            double combined = Math.max(bigram, groonga / (1.0 + groonga)) + (literal ? 0.5 : 0.0);
            return new LexicalHit(item, combined, literal);
        },
                likePattern, likePattern, likePattern, likePattern,
                userId,
                pgroongaQuery, pgroongaQuery, likePattern, likePattern,
                LEXICAL_POOL,
                likePattern, likePattern, likePattern,
                userId,
                pgroongaQuery, likePattern, likePattern,
                LEXICAL_POOL / 2);

        return hits.stream()
                .sorted(Comparator.comparingDouble(LexicalHit::score).reversed())
                .toList();
    }

    private List<LexicalHit> searchLexicalWithTrgm(long userId, String query) {
        String lower = query.toLowerCase(Locale.ROOT);
        String likePattern = "%" + escapeLike(lower) + "%";
        List<LexicalHit> hits = jdbc.query("""
                WITH matched_notes AS (
                    SELECT 'NOTE' AS type, n.id, n.book_id, b.title, n.chapter_title,
                           concat_ws(E'\\n', n.quote, n.content) AS text, n.cfi, NULL::INTEGER AS spine_index, n.color,
                           n.created_at,
                           (lower(COALESCE(n.quote, '')) LIKE ? ESCAPE '\\'
                             OR lower(COALESCE(n.content, '')) LIKE ? ESCAPE '\\'
                             OR lower(b.title) LIKE ? ESCAPE '\\'
                             OR lower(COALESCE(n.chapter_title, '')) LIKE ? ESCAPE '\\') AS literal_hit,
                           GREATEST(
                               word_similarity(?, lower(COALESCE(n.quote, ''))),
                               word_similarity(?, lower(COALESCE(n.content, ''))),
                               word_similarity(?, lower(b.title)) * 0.6,
                               word_similarity(?, lower(COALESCE(n.chapter_title, ''))) * 0.6
                           ) AS trgm_score
                    FROM reading_notes n
                    JOIN books b ON b.id = n.book_id AND b.user_id = n.user_id
                    WHERE n.user_id = ?
                      AND (
                          lower(COALESCE(n.quote, '')) LIKE ? ESCAPE '\\'
                          OR lower(COALESCE(n.content, '')) LIKE ? ESCAPE '\\'
                          OR lower(b.title) LIKE ? ESCAPE '\\'
                          OR lower(COALESCE(n.chapter_title, '')) LIKE ? ESCAPE '\\'
                          OR word_similarity(?, lower(COALESCE(n.quote, ''))) >= ?
                          OR word_similarity(?, lower(COALESCE(n.content, ''))) >= ?
                      )
                    ORDER BY literal_hit DESC, trgm_score DESC, n.created_at DESC
                    LIMIT ?
                ),
                matched_reflections AS (
                    SELECT 'REFLECTION' AS type, r.id, r.book_id, b.title, r.chapter_title,
                           r.content AS text, NULL::TEXT AS cfi, r.spine_index, NULL::TEXT AS color,
                           r.created_at,
                           (lower(r.content) LIKE ? ESCAPE '\\'
                             OR lower(b.title) LIKE ? ESCAPE '\\'
                             OR lower(COALESCE(r.chapter_title, '')) LIKE ? ESCAPE '\\') AS literal_hit,
                           GREATEST(
                               word_similarity(?, lower(r.content)),
                               word_similarity(?, lower(b.title)) * 0.6,
                               word_similarity(?, lower(COALESCE(r.chapter_title, ''))) * 0.6
                           ) AS trgm_score
                    FROM reading_reflections r
                    JOIN books b ON b.id = r.book_id AND b.user_id = r.user_id
                    WHERE r.user_id = ?
                      AND (
                          lower(r.content) LIKE ? ESCAPE '\\'
                          OR lower(b.title) LIKE ? ESCAPE '\\'
                          OR lower(COALESCE(r.chapter_title, '')) LIKE ? ESCAPE '\\'
                          OR word_similarity(?, lower(r.content)) >= ?
                      )
                    ORDER BY literal_hit DESC, trgm_score DESC, r.created_at DESC
                    LIMIT ?
                )
                SELECT type, id, book_id, title, chapter_title, text, cfi, spine_index, color, literal_hit, trgm_score
                FROM matched_notes
                UNION ALL
                SELECT type, id, book_id, title, chapter_title, text, cfi, spine_index, color, literal_hit, trgm_score
                FROM matched_reflections
                """, (rs, i) -> {
            boolean note = "NOTE".equals(rs.getString("type"));
            long id = rs.getLong("id");
            EvidenceItem item = new EvidenceItem(
                    null,
                    note ? EvidenceType.NOTE : EvidenceType.REFLECTION,
                    note ? id : null,
                    note ? null : id,
                    null,
                    rs.getLong("book_id"),
                    rs.getString("title"),
                    rs.getString("chapter_title"),
                    rs.getString("text"),
                    rs.getString("cfi"),
                    rs.getObject("spine_index", Integer.class), note ? NoteColor.valueOf(rs.getString("color")) : null);
            boolean literal = rs.getBoolean("literal_hit");
            double trgm = rs.getDouble("trgm_score");
            double bigram = textScore(query, item);
            double combined = Math.max(bigram, trgm) + (literal ? 0.5 : 0.0);
            return new LexicalHit(item, combined, literal);
        },
                likePattern, likePattern, likePattern, likePattern,
                lower, lower, lower, lower,
                userId,
                likePattern, likePattern, likePattern, likePattern,
                lower, MIN_TRGM_SCORE,
                lower, MIN_TRGM_SCORE,
                LEXICAL_POOL,
                likePattern, likePattern, likePattern,
                lower, lower, lower,
                userId,
                likePattern, likePattern, likePattern,
                lower, MIN_TRGM_SCORE,
                LEXICAL_POOL / 2);

        return hits.stream()
                .filter(hit -> hit.literalMatch() || hit.score() >= MIN_TRGM_SCORE)
                .sorted(Comparator.comparingDouble(LexicalHit::score).reversed())
                .toList();
    }

    private List<SemanticHit> searchSemanticByConcepts(long userId, String query) {
        String vectorJson = embedQuery(query);
        if (vectorJson == null) {
            return List.of();
        }
        return jdbc.query("""
                WITH matched_concepts AS (
                    SELECT c.id, (1.0 - (c.embedding <=> CAST(? AS vector))) AS sim
                    FROM knowledge_concepts c
                    WHERE c.user_id = ? AND c.embedding IS NOT NULL
                    ORDER BY c.embedding <=> CAST(? AS vector)
                    LIMIT 8
                )
                SELECT s.source_type, s.book_id, b.title, n.id AS note_id, r.id AS reflection_id,
                       COALESCE(n.chapter_title, r.chapter_title) AS chapter_title,
                       COALESCE(concat_ws(E'\\n', n.quote, n.content), r.content) AS text,
                       n.cfi, r.spine_index, n.color,
                       MAX(mc.sim) AS semantic_score
                FROM matched_concepts mc
                JOIN knowledge_mentions m ON m.concept_id = mc.id AND m.user_id = ?
                JOIN knowledge_sources s ON s.id = m.source_id AND s.user_id = ?
                JOIN books b ON b.id = s.book_id AND b.user_id = s.user_id
                LEFT JOIN reading_notes n ON n.id = s.note_id AND n.user_id = s.user_id
                LEFT JOIN reading_reflections r ON r.id = s.reflection_id AND r.user_id = s.user_id
                WHERE mc.sim >= ? AND COALESCE(n.id, r.id) IS NOT NULL
                GROUP BY s.source_type, s.book_id, b.title, n.id, r.id, n.chapter_title, r.chapter_title,
                         n.quote, n.content, r.content, n.cfi, r.spine_index, n.color
                ORDER BY semantic_score DESC
                LIMIT ?
                """, (rs, i) -> {
            boolean note = "NOTE".equals(rs.getString("source_type"));
            EvidenceItem item = new EvidenceItem(
                    null,
                    note ? EvidenceType.NOTE : EvidenceType.REFLECTION,
                    note ? rs.getLong("note_id") : null,
                    note ? null : rs.getLong("reflection_id"),
                    null,
                    rs.getLong("book_id"),
                    rs.getString("title"),
                    rs.getString("chapter_title"),
                    rs.getString("text"),
                    rs.getString("cfi"),
                    rs.getObject("spine_index", Integer.class), note ? NoteColor.valueOf(rs.getString("color")) : null);
            return new SemanticHit(item, rs.getDouble("semantic_score"));
        }, vectorJson, userId, vectorJson, userId, userId, MIN_CONCEPT_SIMILARITY, SEMANTIC_POOL);
    }

    private List<LexicalHit> mergeFallbackRecent(long userId, String query, List<LexicalHit> existing) {
        Map<String, LexicalHit> byKey = new LinkedHashMap<>();
        existing.forEach(hit -> byKey.put(key(hit.item()), hit));
        List<EvidenceItem> recent = jdbc.query("""
                (SELECT 'NOTE' AS type, n.id, n.book_id, b.title, n.chapter_title,
                        concat_ws(E'\\n', n.quote, n.content) AS text, n.cfi, NULL::INTEGER AS spine_index, n.color,
                        n.created_at
                 FROM reading_notes n JOIN books b ON b.id = n.book_id AND b.user_id = n.user_id
                 WHERE n.user_id = ? ORDER BY n.created_at DESC LIMIT ?)
                UNION ALL
                (SELECT 'REFLECTION', r.id, r.book_id, b.title, r.chapter_title, r.content, NULL, r.spine_index, NULL::TEXT,
                        r.created_at
                 FROM reading_reflections r JOIN books b ON b.id = r.book_id AND b.user_id = r.user_id
                 WHERE r.user_id = ? ORDER BY r.created_at DESC LIMIT ?)
                """, (rs, i) -> {
            boolean note = "NOTE".equals(rs.getString("type"));
            long id = rs.getLong("id");
            return new EvidenceItem(null, note ? EvidenceType.NOTE : EvidenceType.REFLECTION,
                    note ? id : null, note ? null : id, null, rs.getLong("book_id"), rs.getString("title"),
                    rs.getString("chapter_title"), rs.getString("text"), rs.getString("cfi"),
                    rs.getObject("spine_index", Integer.class), note ? NoteColor.valueOf(rs.getString("color")) : null);
        }, userId, FALLBACK_RECENT_NOTES, userId, FALLBACK_RECENT_REFLECTIONS);

        for (EvidenceItem item : recent) {
            String k = key(item);
            if (byKey.containsKey(k)) {
                continue;
            }
            double score = textScore(query, item);
            if (score >= MIN_TEXT_SCORE) {
                byKey.put(k, new LexicalHit(item, score, false));
            }
        }
        return byKey.values().stream()
                .sorted(Comparator.comparingDouble(LexicalHit::score).reversed())
                .toList();
    }

    private List<EvidenceItem> fuseRrf(List<LexicalHit> lexicalHits, List<SemanticHit> semanticHits, int limit) {
        Map<String, EvidenceItem> items = new LinkedHashMap<>();
        Map<String, Double> scores = new LinkedHashMap<>();

        for (int i = 0; i < lexicalHits.size(); i++) {
            LexicalHit hit = lexicalHits.get(i);
            String k = key(hit.item());
            items.putIfAbsent(k, hit.item());
            double rrf = 1.0 / (RRF_K + i + 1) + (hit.literalMatch() ? 0.02 : 0.0);
            scores.merge(k, rrf, Double::sum);
        }
        for (int i = 0; i < semanticHits.size(); i++) {
            SemanticHit hit = semanticHits.get(i);
            String k = key(hit.item());
            items.putIfAbsent(k, hit.item());
            double rrf = 1.0 / (RRF_K + i + 1);
            scores.merge(k, rrf, Double::sum);
        }

        List<String> orderedKeys = new ArrayList<>(scores.keySet());
        orderedKeys.sort(Comparator.comparingDouble((String k) -> scores.get(k)).reversed());
        return orderedKeys.stream()
                .limit(limit)
                .map(items::get)
                .toList();
    }

    private String embedQuery(String query) {
        if (queryEmbeddingCache != null) {
            return queryEmbeddingCache.embedQueryVectorJsonSafe(embeddingClient, query).orElse(null);
        }
        if (embeddingClient.isEmpty()) {
            return null;
        }
        try {
            EmbeddingClient client = embeddingClient.get();
            List<float[]> vectors = client.embed(List.of(EmbeddingClient.queryText(client, query)));
            if (vectors == null || vectors.size() != 1 || vectors.getFirst().length != VECTOR_DIMENSIONS) {
                return null;
            }
            float[] vector = vectors.getFirst();
            boolean nonzero = false;
            for (float v : vector) {
                if (!Float.isFinite(v)) {
                    return null;
                }
                nonzero |= v != 0f;
            }
            if (!nonzero) {
                return null;
            }
            return objectMapper.writeValueAsString(vector);
        } catch (JsonProcessingException | RuntimeException exception) {
            log.debug("Falling back to lexical-only note search (embedding unavailable): {}", exception.getMessage());
            return null;
        }
    }

    private static double textScore(String query, EvidenceItem item) {
        return Math.max(
                TextSimilarity.score(query, item.text()),
                TextSimilarity.score(query, item.bookTitle() + " " + nullToEmpty(item.chapterTitle())) * 0.6);
    }

    private static String key(EvidenceItem item) {
        return item.type().name() + ":" + (item.type() == EvidenceType.NOTE ? item.noteId() : item.reflectionId());
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
