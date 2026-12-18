package com.readingagent.modules.graph.index;

import com.readingagent.common.scheduling.TaskCancellation;
import com.readingagent.modules.cache.GraphVersionCache;
import com.readingagent.modules.graph.GraphWork;
import com.readingagent.modules.graph.community.GraphCommunityRefreshTrigger;
import com.readingagent.modules.graph.concept.ConceptExtractor;
import com.readingagent.modules.graph.concept.ConceptNormalizer;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.pipeline.embedding.EmbeddingFailures;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Extracts concepts from one note or reflection and links them in the reader's graph.
 * Unchanged text is skipped (content hash), so replays and backfills cost no model calls.
 * With an embedding model, a new concept close enough to an existing one is merged into it.
 */
@Service
public class ConceptIndexer {
    static final int MAX_CONCEPTS = 5;
    private static final int VECTOR_DIMENSIONS = 1536;
    private static final Logger log = LoggerFactory.getLogger(ConceptIndexer.class);

    private final JdbcTemplate jdbc;
    private final ConceptExtractor extractor;
    private final ObjectProvider<EmbeddingClient> embeddingClient;
    private final double mergeSimilarity;
    private final GraphVersionCache graphVersionCache;
    private final GraphCommunityRefreshTrigger communityRefreshTrigger;
    private final GraphWork work;

    public ConceptIndexer(
            JdbcTemplate jdbc,
            GraphWork work,
            ConceptExtractor extractor,
            ObjectProvider<EmbeddingClient> embeddingClient,
            @Value("${graph.concept.merge-similarity:0.9}") double mergeSimilarity,
            Optional<GraphVersionCache> graphVersionCache,
            Optional<GraphCommunityRefreshTrigger> communityRefreshTrigger) {
        this.jdbc = jdbc;
        this.work = work;
        this.extractor = extractor;
        this.embeddingClient = embeddingClient;
        this.mergeSimilarity = mergeSimilarity;
        this.graphVersionCache = graphVersionCache == null ? null : graphVersionCache.orElse(null);
        this.communityRefreshTrigger = communityRefreshTrigger == null
                ? null : communityRefreshTrigger.orElse(null);
    }

    record Source(long id, long bookId, String version, String sourceVersion, String text, String contentHash,
                  boolean indexed) {
    }

    /** @return false when the source no longer exists (deleted before indexing). */
    public boolean index(long userId, KnowledgeSourceType type, long refId) {
        return work.commit(prepare(userId, type, refId));
    }

    public GraphWork.Prepared<Boolean> prepare(long userId, KnowledgeSourceType type, long refId) {
        GraphWork.requireOutsideTransaction();
        Optional<Source> found = load(userId, type, refId, false);
        if (found.isEmpty()) {
            return () -> false;
        }
        Source source = found.get();
        String hash = sha256(source.text());
        boolean unchanged = source.indexed() && hash.equals(source.contentHash());
        Map<String, String> concepts = new LinkedHashMap<>();
        for (String raw : unchanged ? List.<String>of() : extractor.extract(source.text(), MAX_CONCEPTS)) {
            ConceptNormalizer.displayName(raw).ifPresent(name -> {
                String key = ConceptNormalizer.key(name);
                if (!key.isEmpty()) concepts.putIfAbsent(key, name);
            });
            if (concepts.size() >= MAX_CONCEPTS) break;
        }
        Map<String, String> vectors = new LinkedHashMap<>();
        for (var entry : concepts.entrySet()) {
            TaskCancellation.check();
            if (exact(userId, entry.getKey()).isEmpty()) {
                vectors.put(entry.getKey(), embed(entry.getValue()));
            }
        }
        return () -> {
            GraphWork.lockReader(jdbc, userId);
            var latest = load(userId, type, refId, true);
            if (latest.isEmpty() || !source.version().equals(latest.get().version())
                    || source.id() != latest.get().id() || source.bookId() != latest.get().bookId()
                    || !source.text().equals(latest.get().text())) return false;
            if (latest.get().indexed() && hash.equals(latest.get().contentHash())) return true;
            if (unchanged || !source.sourceVersion().equals(latest.get().sourceVersion())) return false;
            return replace(userId, source, hash, concepts, vectors);
        };
    }

    private boolean replace(long userId, Source source, String hash, Map<String, String> concepts,
                            Map<String, String> vectors) {
        jdbc.update("DELETE FROM knowledge_mentions WHERE source_id = ?", source.id());
        for (var concept : concepts.entrySet()) {
            long conceptId = resolveConcept(userId, concept.getKey(), concept.getValue(), vectors.get(concept.getKey()));
            jdbc.update("""
                    INSERT INTO knowledge_mentions (source_id, concept_id, user_id) VALUES (?, ?, ?)
                    ON CONFLICT DO NOTHING
                    """, source.id(), conceptId, userId);
        }
        jdbc.update("UPDATE knowledge_sources SET content_hash = ?, indexed_at = now() WHERE id = ?",
                hash, source.id());
        // Concepts nobody mentions any more would clutter the graph.
        jdbc.update("""
                DELETE FROM knowledge_concepts c WHERE c.user_id = ?
                  AND NOT EXISTS (SELECT 1 FROM knowledge_mentions m WHERE m.concept_id = c.id)
                """, userId);
        if (graphVersionCache != null) {
            GraphWork.afterCommit(() -> graphVersionCache.bump(userId));
        }
        if (communityRefreshTrigger != null) {
            communityRefreshTrigger.recordMutation(userId);
        }
        return true;
    }

    private Optional<Source> load(long userId, KnowledgeSourceType type, long refId, boolean lock) {
        String sql = type == KnowledgeSourceType.NOTE
                ? """
                  SELECT s.id, s.book_id, n.xmin::text AS version, s.xmin::text AS source_version,
                         concat_ws(E'\\n', n.quote, n.content) AS text, s.content_hash,
                         s.indexed_at IS NOT NULL AS indexed
                  FROM knowledge_sources s JOIN reading_notes n ON n.id = s.note_id
                    AND n.user_id = s.user_id AND n.book_id = s.book_id
                  JOIN books b ON b.id = s.book_id AND b.user_id = s.user_id
                  WHERE s.user_id = ? AND s.note_id = ?
                  """
                : """
                  SELECT s.id, s.book_id, r.xmin::text AS version, s.xmin::text AS source_version,
                         r.content AS text, s.content_hash, s.indexed_at IS NOT NULL AS indexed
                  FROM knowledge_sources s JOIN reading_reflections r ON r.id = s.reflection_id
                    AND r.user_id = s.user_id AND r.book_id = s.book_id
                  JOIN books b ON b.id = s.book_id AND b.user_id = s.user_id
                  WHERE s.user_id = ? AND s.reflection_id = ?
                  """;
        if (lock) sql += " FOR UPDATE OF s FOR SHARE OF b, " + (type == KnowledgeSourceType.NOTE ? "n" : "r");
        List<Source> rows = jdbc.query(sql, (rs, i) -> new Source(rs.getLong("id"), rs.getLong("book_id"),
                rs.getString("version"), rs.getString("source_version"),
                rs.getString("text"), rs.getString("content_hash"), rs.getBoolean("indexed")), userId, refId);
        return rows.stream().findFirst();
    }

    private List<Long> exact(long userId, String key) {
        return jdbc.queryForList(
                "SELECT id FROM knowledge_concepts WHERE user_id = ? AND normalized_name = ?", Long.class, userId, key);
    }

    private long resolveConcept(long userId, String key, String name, String vector) {
        List<Long> exact = exact(userId, key);
        if (!exact.isEmpty()) {
            return exact.getFirst();
        }
        if (vector != null) {
            List<Long> near = jdbc.queryForList("""
                    SELECT id FROM knowledge_concepts
                    WHERE user_id = ? AND embedding IS NOT NULL
                      AND 1 - (embedding <=> CAST(? AS vector)) >= ?
                    ORDER BY embedding <=> CAST(? AS vector) LIMIT 1
                    """, Long.class, userId, vector, mergeSimilarity, vector);
            if (!near.isEmpty()) {
                return near.getFirst();
            }
        }
        return jdbc.queryForObject("""
                INSERT INTO knowledge_concepts (user_id, name, normalized_name, embedding)
                VALUES (?, ?, ?, CAST(? AS vector))
                ON CONFLICT (user_id, normalized_name) DO UPDATE SET name = knowledge_concepts.name
                RETURNING id
                """, Long.class, userId, name, key, vector);
    }

    private String embed(String name) {
        EmbeddingClient client = embeddingClient.getIfAvailable();
        if (client == null || client.dimensions() != VECTOR_DIMENSIONS) {
            return null;
        }
        try {
            var response = client.embed(List.of(name));
            if (response == null || response.size() != 1 || response.getFirst() == null
                    || response.getFirst().length != VECTOR_DIMENSIONS) {
                throw new IllegalStateException("Expected one 1536-dimensional concept embedding");
            }
            float[] values = response.getFirst();
            StringBuilder literal = new StringBuilder("[");
            for (int i = 0; i < values.length; i++) {
                if (i > 0) literal.append(',');
                literal.append(values[i]);
            }
            return literal.append(']').toString();
        } catch (RuntimeException exception) {
            TaskCancellation.propagate(exception);
            if (!EmbeddingFailures.allowsLexicalFallback(exception)) throw exception;
            // Synonym merging is a refinement; exact-name matching still works without it.
            log.warn("Concept embedding unavailable; using exact matching: {}", exception.getClass().getSimpleName());
            return null;
        }
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
