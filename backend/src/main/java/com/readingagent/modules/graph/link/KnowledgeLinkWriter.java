package com.readingagent.modules.graph.link;

import com.readingagent.modules.cache.GraphVersionCache;
import com.readingagent.modules.echo.model.EchoCandidate;
import com.readingagent.modules.echo.model.EchoCandidateType;
import com.readingagent.modules.echo.model.EchoJudgement;
import com.readingagent.modules.echo.model.SourceNoteEvidence;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Turns confident judgements into knowledge-graph links. A pair the reader removed keeps its
 * row (removed_at set), so the conflict on dedup_key stops it from coming back.
 */
@Service
public class KnowledgeLinkWriter {
    private final JdbcTemplate jdbc;
    private final double minConfidence;
    private final GraphVersionCache graphVersionCache;

    public KnowledgeLinkWriter(
            JdbcTemplate jdbc,
            @Value("${graph.link.min-confidence:0.6}") double minConfidence) {
        this(jdbc, minConfidence, Optional.empty());
    }

    @Autowired
    public KnowledgeLinkWriter(
            JdbcTemplate jdbc,
            @Value("${graph.link.min-confidence:0.6}") double minConfidence,
            Optional<GraphVersionCache> graphVersionCache) {
        this.jdbc = jdbc;
        this.minConfidence = minConfidence;
        this.graphVersionCache = graphVersionCache == null ? null : graphVersionCache.orElse(null);
    }

    /** @return how many links were added. */
    public int write(long userId, SourceNoteEvidence source, List<EchoJudgement> judgements,
                     Map<String, EchoCandidate> candidates) {
        int added = 0;
        for (EchoJudgement judgement : judgements) {
            EchoCandidate candidate = candidates.get(judgement.candidateKey());
            if (candidate == null || judgement.relationType() == null
                    || judgement.explanation() == null || judgement.explanation().isBlank()
                    || judgement.confidence() == null || judgement.confidence() < minConfidence) {
                continue;
            }
            boolean note = candidate.type() == EchoCandidateType.NOTE;
            added += jdbc.update("""
                    INSERT INTO knowledge_links (user_id, source_note_id, source_book_id, target_type,
                        target_note_id, target_chunk_id, target_book_id, relation_type, explanation,
                        confidence, origin, dedup_key)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'AUTO', ?)
                    ON CONFLICT (user_id, dedup_key) DO NOTHING
                    """, userId, source.noteId(), source.bookId(), candidate.type().name(),
                    note ? candidate.id() : null, note ? null : candidate.id(), candidate.bookId(),
                    judgement.relationType().name(), judgement.explanation().trim(),
                    Math.min(1.0, Math.max(0.0, judgement.confidence())),
                    dedupKey(source.noteId(), candidate));
        }
        if (added > 0 && graphVersionCache != null) {
            graphVersionCache.bump(userId);
        }
        return added;
    }

    /** Same key as 跨书回声 used, so migrated pairs are recognised. */
    static String dedupKey(Long sourceNoteId, EchoCandidate candidate) {
        String value = sourceNoteId + "|" + candidate.type().name() + "|" + candidate.id();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
