package com.readingagent.modules.graph.link;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.cache.GraphVersionCache;
import com.readingagent.modules.echo.model.EchoCandidate;
import com.readingagent.modules.echo.model.EchoCandidateType;
import com.readingagent.modules.echo.model.EchoJudgement;
import com.readingagent.modules.echo.model.SourceNoteEvidence;
import com.readingagent.modules.graph.GraphWork;
import com.readingagent.modules.graph.community.GraphCommunityRefreshTrigger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Turns confident judgements or reader-confirmed proposals into knowledge-graph links.
 * A pair the reader removed keeps its row (removed_at set), so auto-judgements do not re-create it,
 * whereas explicit manual confirmation restores and updates the link.
 */
@Service
public class KnowledgeLinkWriter {
    private static final Set<String> ALLOWED_RELATIONS = Set.of("COMPLEMENT", "CONTRAST", "EXTENDS");

    private final JdbcTemplate jdbc;
    private final double minConfidence;
    private final GraphVersionCache graphVersionCache;
    private final GraphCommunityRefreshTrigger communityRefreshTrigger;

    public KnowledgeLinkWriter(
            JdbcTemplate jdbc,
            @Value("${graph.link.min-confidence:0.6}") double minConfidence) {
        this(jdbc, minConfidence, Optional.empty(), Optional.empty());
    }

    public KnowledgeLinkWriter(
            JdbcTemplate jdbc,
            @Value("${graph.link.min-confidence:0.6}") double minConfidence,
            Optional<GraphVersionCache> graphVersionCache) {
        this(jdbc, minConfidence, graphVersionCache, Optional.empty());
    }

    @Autowired
    public KnowledgeLinkWriter(
            JdbcTemplate jdbc,
            @Value("${graph.link.min-confidence:0.6}") double minConfidence,
            Optional<GraphVersionCache> graphVersionCache,
            Optional<GraphCommunityRefreshTrigger> communityRefreshTrigger) {
        this.jdbc = jdbc;
        this.minConfidence = minConfidence;
        this.graphVersionCache = graphVersionCache == null ? null : graphVersionCache.orElse(null);
        this.communityRefreshTrigger = communityRefreshTrigger == null
                ? null : communityRefreshTrigger.orElse(null);
    }

    /** @return how many links were added. */
    @Transactional
    public int write(long userId, SourceNoteEvidence source, List<EchoJudgement> judgements,
                     Map<String, EchoCandidate> candidates) {
        if (judgements.isEmpty()) return 0;
        GraphWork.lockReader(jdbc, userId);
        if (!currentNote(userId, source.noteId(), source.bookId(), source.bookTitle(), source.cfiRange(),
                source.chapterTitle(), source.quoteText(), source.noteContent())) return 0;
        int added = 0;
        for (EchoJudgement judgement : judgements) {
            EchoCandidate candidate = candidates.get(judgement.candidateKey());
            if (candidate == null || judgement.relationType() == null
                    || judgement.explanation() == null || judgement.explanation().isBlank()
                    || judgement.confidence() == null || !Double.isFinite(judgement.confidence())
                    || judgement.confidence() < minConfidence) {
                continue;
            }
            boolean note = candidate.type() == EchoCandidateType.NOTE;
            if (note) {
                if (source.noteId().equals(candidate.id()) || !currentNote(userId, candidate.id(),
                        candidate.bookId(), candidate.bookTitle(), candidate.cfiRange(), candidate.chapterTitle(),
                        candidate.quoteText(), candidate.content())) continue;
            } else if (source.bookId().equals(candidate.bookId()) || !currentChunk(userId, candidate)) {
                continue;
            }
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
                    dedupKey(source.noteId(), candidate.type().name(), candidate.id()));
        }
        if (added > 0) {
            if (graphVersionCache != null) {
                GraphWork.afterCommit(() -> graphVersionCache.bump(userId));
            }
            if (communityRefreshTrigger != null) {
                communityRefreshTrigger.recordMutation(userId);
            }
        }
        return added;
    }

    private boolean currentNote(long userId, long id, long book, String title, String cfi,
                                String chapter, String quote, String content) {
        return !jdbc.queryForList("""
                SELECT n.id FROM reading_notes n JOIN books b ON b.id=n.book_id AND b.user_id=n.user_id
                WHERE n.user_id=? AND n.id=? AND n.book_id=? AND b.title=? AND n.cfi=?
                  AND n.chapter_title IS NOT DISTINCT FROM ? AND n.quote IS NOT DISTINCT FROM ?
                  AND n.content IS NOT DISTINCT FROM ? FOR SHARE OF n, b
                """, Long.class, userId, id, book, title, cfi, chapter, quote, content).isEmpty();
    }

    private boolean currentChunk(long userId, EchoCandidate candidate) {
        return !jdbc.queryForList("""
                SELECT c.id FROM book_chunks c JOIN books b ON b.id=c.book_id AND b.user_id=c.user_id
                JOIN parse_jobs j ON j.book_id=c.book_id AND j.user_id=c.user_id
                  AND j.status='READY' AND j.embedding_model=c.embedding_model
                WHERE c.user_id=? AND c.id=? AND c.book_id=? AND b.title=? AND c.content=?
                  AND c.anchor_json->>'chapterTitle' IS NOT DISTINCT FROM ?
                  AND c.anchor_json->>'spineIndex'=?
                  AND c.anchor_json->>'excerpt' IS NOT DISTINCT FROM ? FOR SHARE OF c, b, j
                """, Long.class, userId, candidate.id(), candidate.bookId(), candidate.bookTitle(),
                candidate.content(), candidate.chapterTitle(), String.valueOf(candidate.spineIndex()),
                candidate.quoteText()).isEmpty();
    }

    /**
     * Persists a reader-confirmed knowledge-graph link (e.g. from a Reading Agent Human-in-the-Loop proposal).
     */
    @Transactional
    public Long writeManual(
            long userId,
            long sourceNoteId,
            Long targetNoteId,
            Long targetChunkId,
            String relationType,
            String explanation) {
        String normalizedRelation = relationType == null ? "" : relationType.trim().toUpperCase();
        String trimmedExplanation = explanation == null ? "" : explanation.strip();
        if (!ALLOWED_RELATIONS.contains(normalizedRelation)) {
            throw new BusinessException("relationType must be COMPLEMENT, CONTRAST, or EXTENDS");
        }
        if (trimmedExplanation.isEmpty()) {
            throw new BusinessException("explanation is required");
        }
        if ((targetNoteId == null && targetChunkId == null)
                || (targetNoteId != null && targetChunkId != null)) {
            throw new BusinessException("Provide exactly one of targetNoteId or targetChunkId");
        }
        if (targetNoteId != null && targetNoteId.equals(sourceNoteId)) {
            throw new BusinessException("Cannot link a note to itself");
        }

        GraphWork.lockReader(jdbc, userId);
        List<Long> sourceBooks = jdbc.queryForList(
                "SELECT book_id FROM reading_notes WHERE id = ? AND user_id = ? FOR SHARE",
                Long.class, sourceNoteId, userId);
        if (sourceBooks.isEmpty()) {
            throw new BusinessException(404, "Source note not found");
        }
        long sourceBookId = sourceBooks.getFirst();

        String targetType;
        long targetRefId;
        long targetBookId;
        if (targetNoteId != null) {
            List<Long> targetBooks = jdbc.queryForList(
                    "SELECT book_id FROM reading_notes WHERE id = ? AND user_id = ? FOR SHARE",
                    Long.class, targetNoteId, userId);
            if (targetBooks.isEmpty()) {
                throw new BusinessException(404, "Target note not found");
            }
            targetType = EchoCandidateType.NOTE.name();
            targetRefId = targetNoteId;
            targetBookId = targetBooks.getFirst();
        } else {
            List<Long> targetBooks = jdbc.queryForList(
                    "SELECT book_id FROM book_chunks WHERE id = ? AND user_id = ? FOR SHARE",
                    Long.class, targetChunkId, userId);
            if (targetBooks.isEmpty()) {
                throw new BusinessException(404, "Target passage not found");
            }
            targetType = EchoCandidateType.CHUNK.name();
            targetRefId = targetChunkId;
            targetBookId = targetBooks.getFirst();
        }

        Long linkId = jdbc.queryForObject("""
                INSERT INTO knowledge_links (user_id, source_note_id, source_book_id, target_type,
                    target_note_id, target_chunk_id, target_book_id, relation_type, explanation,
                    confidence, origin, dedup_key)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1.000, 'MANUAL', ?)
                ON CONFLICT (user_id, dedup_key) DO UPDATE
                SET relation_type = EXCLUDED.relation_type,
                    explanation = EXCLUDED.explanation,
                    confidence = 1.000,
                    origin = 'MANUAL',
                    removed_at = NULL,
                    updated_at = now()
                RETURNING id
                """, Long.class,
                userId, sourceNoteId, sourceBookId, targetType,
                targetNoteId, targetChunkId, targetBookId,
                normalizedRelation, trimmedExplanation.length() > 500
                        ? trimmedExplanation.substring(0, 500) : trimmedExplanation,
                dedupKey(sourceNoteId, targetType, targetRefId));

        if (graphVersionCache != null) {
            GraphWork.afterCommit(() -> graphVersionCache.bump(userId));
        }
        if (communityRefreshTrigger != null) {
            communityRefreshTrigger.recordMutation(userId);
        }
        return linkId;
    }

    /** Same key as 跨书回声 used, so migrated pairs are recognised. */
    static String dedupKey(Long sourceNoteId, EchoCandidate candidate) {
        return dedupKey(sourceNoteId, candidate.type().name(), candidate.id());
    }

    static String dedupKey(Long sourceNoteId, String targetType, Long targetId) {
        String value = sourceNoteId + "|" + targetType + "|" + targetId;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
