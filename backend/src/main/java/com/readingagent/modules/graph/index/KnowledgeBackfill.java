package com.readingagent.modules.graph.index;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.scheduling.TaskCancellation;
import com.readingagent.common.security.UserContext;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Indexes sources that no event covered: notes and reflections written before the graph existed,
 * and any whose event ended in the dead-letter queue. Sources younger than a grace period are
 * left to their outbox event, so the two paths rarely do the same work.
 */
@Service
public class KnowledgeBackfill {
    private static final Logger log = LoggerFactory.getLogger(KnowledgeBackfill.class);
    static final String GRACE = "10 minutes";

    private final JdbcTemplate jdbc;
    private final ConceptIndexer indexer;
    private final int batchSize;

    public KnowledgeBackfill(
            JdbcTemplate jdbc,
            ConceptIndexer indexer,
            @Value("${graph.backfill.batch-size:20}") int batchSize) {
        this.jdbc = jdbc;
        this.indexer = indexer;
        this.batchSize = batchSize;
    }

    record Pending(long userId, KnowledgeSourceType type, long refId) {
    }

    /** @return how many sources were indexed in this run. */
    public int runOnce() {
        TaskCancellation.check();
        List<Pending> pending = jdbc.query("""
                SELECT user_id, source_type, COALESCE(note_id, reflection_id) AS ref_id
                FROM knowledge_sources
                WHERE indexed_at IS NULL AND created_at < now() - CAST(? AS INTERVAL)
                ORDER BY id
                LIMIT ?
                """, (rs, i) -> new Pending(rs.getLong("user_id"),
                KnowledgeSourceType.valueOf(rs.getString("source_type")), rs.getLong("ref_id")), GRACE, batchSize);
        int indexed = 0;
        for (Pending source : pending) {
            TaskCancellation.check();
            try {
                if (UserContext.callAs(source.userId(),
                        () -> indexer.index(source.userId(), source.type(), source.refId()))) {
                    indexed++;
                }
            } catch (BusinessException exception) {
                if (exception.getCode() == 503) {
                    // No language model configured: nothing in this batch can succeed.
                    log.debug("Knowledge backfill paused: {}", exception.getMessage());
                    break;
                }
                log.warn("Knowledge backfill skipped {} {}: {}", source.type(), source.refId(), exception.getMessage());
            } catch (RuntimeException exception) {
                TaskCancellation.propagate(exception);
                log.warn("Knowledge backfill skipped {} {}", source.type(), source.refId(), exception);
            }
        }
        if (indexed > 0) {
            log.info("Knowledge backfill indexed {} of {} sources", indexed, pending.size());
        }
        return indexed;
    }
}
