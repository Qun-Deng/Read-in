package com.readingagent.modules.graph.index;

import com.readingagent.modules.cache.GraphVersionCache;
import com.readingagent.modules.graph.community.GraphCommunityRefreshTrigger;
import com.readingagent.modules.graph.concept.ConceptExtractor;
import com.readingagent.modules.graph.concept.ConceptNormalizer;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    public ConceptIndexer(
            JdbcTemplate jdbc,
            ConceptExtractor extractor,
            ObjectProvider<EmbeddingClient> embeddingClient,
            @Value("${graph.concept.merge-similarity:0.9}") double mergeSimilarity) {
        this(jdbc, extractor, embeddingClient, mergeSimilarity, Optional.empty(), Optional.empty());
    }

    public ConceptIndexer(
            JdbcTemplate jdbc,
            ConceptExtractor extractor,
            ObjectProvider<EmbeddingClient> embeddingClient,
            @Value("${graph.concept.merge-similarity:0.9}") double mergeSimilarity,
            Optional<GraphVersionCache> graphVersionCache) {
        this(jdbc, extractor, embeddingClient, mergeSimilarity, graphVersionCache, Optional.empty());
    }

    @Autowired
    public ConceptIndexer(
            JdbcTemplate jdbc,
            ConceptExtractor extractor,
            ObjectProvider<EmbeddingClient> embeddingClient,
            @Value("${graph.concept.merge-similarity:0.9}") double mergeSimilarity,
            Optional<GraphVersionCache> graphVersionCache,
            Optional<GraphCommunityRefreshTrigger> communityRefreshTrigger) {
        this.jdbc = jdbc;
        this.extractor = extractor;
        this.embeddingClient = embeddingClient;
        this.mergeSimilarity = mergeSimilarity;
        this.graphVersionCache = graphVersionCache == null ? null : graphVersionCache.orElse(null);
        this.communityRefreshTrigger = communityRefreshTrigger == null
                ? null : communityRefreshTrigger.orElse(null);
    }

    record Source(long id, long userId, String text, String contentHash, boolean indexed) {
    }

    /** @return false when the source no longer exists (deleted before indexing). */
    @Transactional
    public boolean index(long userId, KnowledgeSourceType type, long refId) {
        Optional<Source> found = load(userId, type, refId);
        if (found.isEmpty()) {
            return false;
        }
        Source source = found.get();
        String hash = sha256(source.text());
        if (source.indexed() && hash.equals(source.contentHash())) {
            return true;
        }
        Map<String, String> concepts = new LinkedHashMap<>();
        for (String raw : extractor.extract(source.text(), MAX_CONCEPTS)) {
            ConceptNormalizer.displayName(raw).ifPresent(name -> {
                String key = ConceptNormalizer.key(name);
                if (!key.isEmpty()) concepts.putIfAbsent(key, name);
            });
        }
        // A delayed delivery may finish extraction after a newer edit. Recheck under
        // the source lock instead of replacing the new mentions with the old result.
        if (jdbc.queryForList("SELECT id FROM knowledge_sources WHERE id=? AND user_id=? FOR UPDATE",
                Long.class,source.id(),userId).isEmpty()) return false;
        var latest = load(userId,type,refId);
        if (latest.isEmpty() || latest.get().id()!=source.id() || !latest.get().text().equals(source.text())) return false;
        if (latest.get().indexed() && hash.equals(latest.get().contentHash())) return true;
        jdbc.update("DELETE FROM knowledge_mentions WHERE source_id = ?", source.id());
        for (var concept : concepts.entrySet()) {
            long conceptId = resolveConcept(userId, concept.getKey(), concept.getValue());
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
            graphVersionCache.bump(userId);
        }
        if (communityRefreshTrigger != null) {
            communityRefreshTrigger.recordMutation(userId);
        }
        return true;
    }

    private Optional<Source> load(long userId, KnowledgeSourceType type, long refId) {
        String sql = type == KnowledgeSourceType.NOTE
                ? """
                  SELECT s.id, s.user_id, concat_ws(E'\\n', n.quote, n.content) AS text, s.content_hash,
                         s.indexed_at IS NOT NULL AS indexed
                  FROM knowledge_sources s JOIN reading_notes n ON n.id = s.note_id
                  WHERE s.user_id = ? AND s.note_id = ?
                  """
                : """
                  SELECT s.id, s.user_id, r.content AS text, s.content_hash, s.indexed_at IS NOT NULL AS indexed
                  FROM knowledge_sources s JOIN reading_reflections r ON r.id = s.reflection_id
                  WHERE s.user_id = ? AND s.reflection_id = ?
                  """;
        List<Source> rows = jdbc.query(sql, (rs, i) -> new Source(rs.getLong("id"), rs.getLong("user_id"),
                rs.getString("text"), rs.getString("content_hash"), rs.getBoolean("indexed")), userId, refId);
        return rows.stream().findFirst();
    }

    private long resolveConcept(long userId, String key, String name) {
        List<Long> exact = jdbc.queryForList(
                "SELECT id FROM knowledge_concepts WHERE user_id = ? AND normalized_name = ?", Long.class, userId, key);
        if (!exact.isEmpty()) {
            return exact.getFirst();
        }
        String vector = embed(name);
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
            float[] values = client.embed(List.of(name)).getFirst();
            if (values.length != VECTOR_DIMENSIONS) return null;
            StringBuilder literal = new StringBuilder("[");
            for (int i = 0; i < values.length; i++) {
                if (i > 0) literal.append(',');
                literal.append(values[i]);
            }
            return literal.append(']').toString();
        } catch (RuntimeException exception) {
            // Synonym merging is a refinement; exact-name matching still works without it.
            log.warn("Concept embedding failed, falling back to exact matching: {}", exception.getMessage());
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
