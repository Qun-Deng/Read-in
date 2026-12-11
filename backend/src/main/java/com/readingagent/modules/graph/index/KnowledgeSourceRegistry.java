package com.readingagent.modules.graph.index;

import com.readingagent.modules.cache.GraphVersionCache;
import com.readingagent.modules.event.outbox.DomainOutboxWriter;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Called inside the note / reflection transaction: records the source and enqueues indexing
 * through the outbox, so the graph catches up even if the broker is briefly down.
 */
@Service
public class KnowledgeSourceRegistry {
    private final JdbcTemplate jdbc;
    private final DomainOutboxWriter outboxWriter;
    private final GraphVersionCache graphVersionCache;

    public KnowledgeSourceRegistry(JdbcTemplate jdbc, DomainOutboxWriter outboxWriter) {
        this(jdbc, outboxWriter, Optional.empty());
    }

    @Autowired
    public KnowledgeSourceRegistry(
            JdbcTemplate jdbc,
            DomainOutboxWriter outboxWriter,
            Optional<GraphVersionCache> graphVersionCache) {
        this.jdbc = jdbc;
        this.outboxWriter = outboxWriter;
        this.graphVersionCache = graphVersionCache == null ? null : graphVersionCache.orElse(null);
    }

    public void noteSaved(Long userId, Long bookId, Long noteId) {
        jdbc.update("""
                INSERT INTO knowledge_sources (user_id, book_id, source_type, note_id)
                VALUES (?, ?, 'NOTE', ?) ON CONFLICT (note_id) DO NOTHING
                """, userId, bookId, noteId);
        enqueue(KnowledgeSourceType.NOTE, noteId, userId);
        if (graphVersionCache != null && userId != null) {
            graphVersionCache.bump(userId);
        }
    }

    public void reflectionSaved(Long userId, Long bookId, Long reflectionId) {
        jdbc.update("""
                INSERT INTO knowledge_sources (user_id, book_id, source_type, reflection_id)
                VALUES (?, ?, 'REFLECTION', ?) ON CONFLICT (reflection_id) DO NOTHING
                """, userId, bookId, reflectionId);
        enqueue(KnowledgeSourceType.REFLECTION, reflectionId, userId);
        if (graphVersionCache != null && userId != null) {
            graphVersionCache.bump(userId);
        }
    }

    public void enqueue(KnowledgeSourceType type, Long refId, Long userId) {
        // Each save is its own event: an edited note must be re-indexed even if an earlier event was consumed.
        String key = "knowledge-source:" + type.name().toLowerCase() + ":" + refId + ":" + UUID.randomUUID();
        outboxWriter.enqueue(key, KnowledgeSourceSavedEvent.EVENT_TYPE,
                new KnowledgeSourceSavedEvent(key, type, refId, userId));
    }
}
