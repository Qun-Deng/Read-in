package com.readingagent.modules.readingagent.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.assistant.model.vo.AssistantCitationVO;
import com.readingagent.modules.readingagent.model.AgentActionProposal;
import com.readingagent.modules.readingagent.model.ComparisonClarification;
import com.readingagent.modules.readingagent.model.ConfirmAgentProposalResponseVO;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ReadingLink;
import com.readingagent.modules.readingagent.model.ReadingAgentResponseVO;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Unified conversation store supporting both {@code BOOK} and {@code LIBRARY} sessions in the shared
 * {@code chat_sessions} / {@code chat_messages} tables, recording V27 scope metadata and action proposals.
 */
@Service
public class AgentConversationStore {

    public record Turn(
            Long sessionId,
            UUID requestId,
            Long questionId,
            Long answerId,
            String sessionScope,
            ReadingAgentResponseVO replayResponse,
            ComparisonClarification.Reply reply,
            Map<Integer, ConfirmAgentProposalResponseVO> actionReceipts) {
        public Turn(Long sessionId, UUID requestId, Long questionId, Long answerId, String sessionScope,
                    ReadingAgentResponseVO replayResponse, ComparisonClarification.Reply reply) {
            this(sessionId, requestId, questionId, answerId, sessionScope, replayResponse, reply, Map.of());
        }
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final UUID owner = UUID.randomUUID();
    public record TurnStatus(UUID requestId, long sessionId, String state) {}

    public TurnStatus status(long userId, UUID requestId) {
        var rows = jdbc.query("""
                SELECT session_id, CASE
                    WHEN status='PENDING' AND agent_cancel_requested THEN 'CANCELLING'
                    WHEN status='FAILED' AND (agent_cancel_requested OR error_message='Client disconnected') THEN 'CANCELLED'
                    ELSE status END AS state
                FROM chat_messages WHERE user_id=? AND request_id=? AND role='ASSISTANT' AND agent_owner IS NOT NULL
                """,(rs,i)->new TurnStatus(requestId,rs.getLong("session_id"),rs.getString("state")),userId,requestId);
        if (rows.isEmpty()) throw new BusinessException(404,"未找到本次问答");
        return rows.getFirst();
    }

    @Transactional
    public TurnStatus cancel(long userId, UUID requestId) {
        jdbc.update("""
                UPDATE chat_messages SET agent_cancel_requested=true
                WHERE user_id=? AND request_id=? AND role='ASSISTANT' AND status='PENDING'
                  AND agent_owner IS NOT NULL AND NOT agent_cancel_requested
                """,userId,requestId);
        return status(userId,requestId);
    }

    public java.util.Set<Long> renew(Long[] answers) {
        return new java.util.HashSet<>(jdbc.queryForList("""
                UPDATE chat_messages SET agent_lease_until=clock_timestamp()+interval '60 seconds'
                WHERE id=ANY(?) AND agent_owner=? AND role='ASSISTANT' AND status='PENDING'
                  AND NOT agent_cancel_requested AND agent_lease_until>clock_timestamp()
                RETURNING id
                """,Long.class,answers,owner));
    }

    public AgentConversationStore(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public Turn startTurn(ResolvedScope scope, ReadingAgentRequest request) {
        long userId = scope.userId();
        UUID requestId = scope.requestId();
        Long sessionId = request.sessionId();
        String question = request.question().strip();
        String expectedSessionScope = scope.level() == ScopeLevel.LIBRARY ? "LIBRARY" : "BOOK";
        var link = request.readingLink();
        if (link != null) link.validate(request, scope);

        // Serialize only the short create-or-replay transaction, never a model invocation.
        Boolean claimed = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(hashtextextended(?, ?))",
                Boolean.class, requestId.toString(), userId);
        if (!Boolean.TRUE.equals(claimed)) {
            throw new BusinessException(409, "This question is already being answered");
        }
        // A retry after the meta event can legitimately supply the newly assigned session ID.
        String fingerprintInput = toJson(new Object[] {question, request.intentHint(), request.effectiveScope(),
                scope.maxChunkIndex(), scope.zoneId().getId()});
        if (request.replyTo() != null) fingerprintInput += ":" + request.replyTo();
        if (link != null) fingerprintInput += ":" + toJson(link);
        List<Turn> existing = jdbc.query("""
                SELECT q.session_id, q.id AS question_id, s.scope AS session_scope, s.reading_link_closed,
                       a.id AS answer_id, a.status, a.content, a.actions::text AS actions,
                       a.agent_usage, a.agent_clarification, a.agent_action_receipts,
                       q.agent_visible_chars, q.spoiler_guard,
                       q.agent_request_hash = sha256(convert_to(?, 'UTF8')) AS matches_request
                FROM chat_messages q
                JOIN chat_sessions s ON s.id = q.session_id AND s.user_id = q.user_id
                LEFT JOIN chat_messages a ON a.user_id = q.user_id AND a.session_id = q.session_id
                    AND a.request_id = q.request_id AND a.role = 'ASSISTANT'
                WHERE q.user_id = ? AND q.request_id = ? AND q.role = 'USER'
                """, (rs, i) -> {
            long existingSession = rs.getLong("session_id");
            if (link != null) {
                if (rs.getBoolean("reading_link_closed")) throw expiredLink();
                requireOrigin(userId, link);
            }
            Integer visible = rs.getObject("agent_visible_chars", Integer.class);
            if (!rs.getBoolean("matches_request") || (sessionId != null && sessionId != existingSession)
                    || (scope.spoilerGuard() && (!rs.getBoolean("spoiler_guard")
                    || (scope.visibleChars() != null && (visible == null || visible > scope.visibleChars()))))) {
                throw new BusinessException(409, "Request ID belongs to a different reading context");
            }
            long answerId = rs.getLong("answer_id");
            if ("FAILED".equals(rs.getString("status"))) {
                throw new BusinessException(410, "本次生成已结束，无法恢复。可以重新提问。");
            }
            if (!"COMPLETED".equals(rs.getString("status"))) {
                throw new BusinessException(409, "Request already exists and cannot be replayed");
            }
            var pending = read(rs.getString("agent_clarification"), ComparisonClarification.class);
            ReadingAgentResponseVO replay = new ReadingAgentResponseVO(
                    existingSession, requestId, scope.level().name(), scope.spoilerGuard(),
                    rs.getString("content"), loadCitations(userId, answerId), parseActions(rs.getString("actions")),
                    read(rs.getString("agent_usage"), ReadingAgentResponseVO.TurnUsage.class),
                    pending == null ? List.of() : pending.choices());
            return new Turn(existingSession, requestId, rs.getLong("question_id"), answerId,
                    rs.getString("session_scope"), replay, null, receipts(rs.getString("agent_action_receipts")));
        }, fingerprintInput, userId, requestId);

        if (!existing.isEmpty()) {
            return existing.getFirst();
        }

        long resolvedSession;
        if (sessionId == null) {
            resolvedSession = "LIBRARY".equals(expectedSessionScope)
                    ? jdbc.queryForObject("""
                            INSERT INTO chat_sessions (user_id, book_id, scope)
                            VALUES (?, NULL, 'LIBRARY') RETURNING id
                            """, Long.class, userId)
                    : jdbc.queryForObject("""
                            INSERT INTO chat_sessions (user_id, book_id, scope)
                            VALUES (?, ?, 'BOOK') RETURNING id
                            """, Long.class, userId, scope.bookId());
        } else {
            int touched = "LIBRARY".equals(expectedSessionScope)
                    ? jdbc.update("""
                            UPDATE chat_sessions SET updated_at = now()
                            WHERE id = ? AND user_id = ? AND scope = 'LIBRARY'
                            """, sessionId, userId)
                    : jdbc.update("""
                            UPDATE chat_sessions SET updated_at = now()
                            WHERE id = ? AND user_id = ? AND scope = 'BOOK' AND book_id = ?
                            """, sessionId, userId, scope.bookId());
            if (touched == 0) {
                throw new BusinessException(404, "Conversation not found");
            }
            resolvedSession = sessionId;
        }

        if (link != null) validateLink(userId, request, link);
        var reply = sessionId == null || link != null ? null : previousChoice(scope, request, sessionId);
        if (link == null && request.replyTo() != null && reply == null) {
            throw new BusinessException(409, "版本选择已失效，请重新提出比较问题。");
        }
        String selectionQuote = scope.selection() == null || scope.selection().quote() == null
                ? null
                : truncate(scope.selection().quote().strip(), 2000);

        long questionId = jdbc.queryForObject("""
                INSERT INTO chat_messages (
                    session_id, user_id, request_id, role, content, status,
                    scope_level, spoiler_guard, selection_quote, max_chunk_index, agent_visible_chars, agent_request_hash, reading_link
                ) VALUES (?, ?, ?, 'USER', ?, 'COMPLETED', ?, ?, ?, ?, ?, sha256(convert_to(?, 'UTF8')), CAST(? AS jsonb)) RETURNING id
                """, Long.class,
                resolvedSession, userId, requestId, question,
                scope.level().name(), scope.spoilerGuard(), selectionQuote, scope.maxChunkIndex(), scope.visibleChars(),
                fingerprintInput, link == null ? null : toJson(link));

        long answerId = jdbc.queryForObject("""
                INSERT INTO chat_messages (session_id, user_id, request_id, role, status,agent_owner,agent_lease_until)
                VALUES (?, ?, ?, 'ASSISTANT', 'PENDING',?,clock_timestamp()+interval '60 seconds') RETURNING id
                """, Long.class, resolvedSession, userId, requestId,owner);

        return new Turn(resolvedSession, requestId, questionId, answerId, expectedSessionScope, null, reply);
    }

    private static BusinessException expiredLink() {
        return new BusinessException(409, "联想已失效，请回到本书重新选择依据。");
    }

    private void validateLink(long userId, ReadingAgentRequest request, ReadingLink link) {
        requireOrigin(userId, link);
        if (link.step() == ReadingLink.Step.DISCOVER) return;
        // startTurn already holds the session row lock, so only one continuation wins.
        Boolean valid = jdbc.query("""
                SELECT q.reading_link FROM chat_sessions s
                JOIN chat_messages a ON a.session_id=s.id AND a.user_id=s.user_id
                JOIN chat_messages q ON q.session_id=s.id AND q.user_id=s.user_id AND q.request_id=a.request_id
                WHERE s.user_id=? AND s.id=? AND NOT s.reading_link_closed
                  AND q.role='USER' AND a.role='ASSISTANT' AND a.request_id=? AND a.status='COMPLETED'
                  AND a.updated_at > now() - interval '15 minutes'
                  AND NOT EXISTS (SELECT FROM chat_messages m WHERE m.session_id=s.id AND m.id>a.id)
                  AND EXISTS (SELECT FROM chat_message_citations c JOIN book_chunks b ON b.id=c.chunk_id
                              WHERE c.message_id=a.id AND b.user_id=s.user_id AND b.book_id=?)
                """, rs -> rs.next() && link.follows(read(rs.getString(1), ReadingLink.class)),
                userId, request.sessionId(), request.replyTo(), link.targetBookId());
        if (!Boolean.TRUE.equals(valid)) throw expiredLink();
    }

    public void requireOrigin(long userId, ReadingLink link) {
        Boolean valid = jdbc.queryForObject("""
                SELECT EXISTS (SELECT FROM chat_messages a JOIN chat_sessions s
                  ON a.user_id=s.user_id AND a.session_id=s.id
                  WHERE a.user_id=? AND a.request_id=? AND a.role='ASSISTANT' AND a.status='COMPLETED'
                    AND s.scope='BOOK' AND s.book_id=? AND a.updated_at > now() - interval '30 minutes'
                    AND NOT EXISTS (SELECT FROM chat_messages m WHERE m.session_id=s.id AND m.id>a.id))
                """, Boolean.class, userId, link.originRequestId(), link.sourceBookId());
        if (!Boolean.TRUE.equals(valid)) throw expiredLink();
    }

    public void closeLink(long userId, long sessionId) {
        jdbc.update("""
                UPDATE chat_sessions s SET reading_link_closed=true
                WHERE id=? AND user_id=? AND scope='LIBRARY'
                  AND EXISTS (SELECT FROM chat_messages m WHERE m.session_id=s.id AND m.reading_link IS NOT NULL)
                """, sessionId, userId);
    }

    // Called from the confirmation transaction. Replays with a saved receipt do not write again.
    public void requireActiveDraft(long userId, long answerId) {
        var links = jdbc.query("""
                SELECT q.reading_link FROM chat_messages a
                JOIN chat_sessions s ON a.session_id=s.id AND a.user_id=s.user_id
                JOIN chat_messages q ON a.user_id=q.user_id AND a.session_id=q.session_id AND a.request_id=q.request_id
                WHERE a.user_id=? AND a.id=? AND q.role='USER' AND NOT s.reading_link_closed
                    AND q.reading_link->>'step'='DRAFT' AND a.updated_at>now()-interval '15 minutes'
                    AND NOT EXISTS (SELECT FROM chat_messages m WHERE m.session_id=s.id AND m.id>a.id)
                    AND (SELECT count(DISTINCT k.book_id) FROM chat_message_citations c
                         JOIN book_chunks k ON k.id=c.chunk_id AND k.user_id=c.user_id
                         WHERE c.message_id=a.id AND c.user_id=s.user_id)=2
                FOR UPDATE OF s
                """, (rs, i) -> read(rs.getString(1), ReadingLink.class), userId, answerId);
        if (links.isEmpty()) throw expiredLink();
        requireOrigin(userId, links.getFirst());
    }

    // Called under the session row lock. Never skip an intervening question, even a failed one.
    private ComparisonClarification.Reply previousChoice(ResolvedScope scope, ReadingAgentRequest request, long sessionId) {
        if (scope.level() != ScopeLevel.LIBRARY || scope.bookId() != null || scope.spoilerGuard()
                || scope.selection() != null || scope.graphAnchor() != null || request.intentHint() != null) return null;
        return jdbc.query("""
                SELECT a.request_id, a.agent_clarification, q.content
                FROM (SELECT * FROM chat_messages WHERE user_id = ? AND session_id = ?
                      ORDER BY id DESC LIMIT 1) a
                JOIN chat_messages q ON q.id = (a.agent_clarification ->> 'questionId')::bigint
                     AND q.session_id = a.session_id AND q.user_id = a.user_id AND q.role = 'USER'
                     AND q.status = 'COMPLETED' AND q.scope_level = 'LIBRARY'
                WHERE a.role = 'ASSISTANT' AND a.status = 'COMPLETED'
                  AND a.updated_at > now() - interval '15 minutes'
                """, rs -> {
            if (!rs.next() || (request.replyTo() != null && !request.replyTo().equals(rs.getObject("request_id")))) {
                return null;
            }
            var pending = read(rs.getString("agent_clarification"), ComparisonClarification.class);
            return pending != null && pending.external() == scope.allowExternalKnowledge()
                    ? pending.resolve(rs.getString("content"), request.question()) : null;
        }, scope.userId(), sessionId);
    }

    public List<HistoryMessage> history(ResolvedScope scope, long sessionId, long beforeMessageId, int limit) {
        if (scope.spoilerGuard() && scope.maxChunkIndex() == null) {
            return List.of();
        }
        // Scope belongs to the question. Keep or drop the entire pair, including after a rewind.
        // An index rebuilt since the question was asked cannot establish the old reading boundary.
        return jdbc.query("""
                SELECT q.content AS question, a.content AS answer
                FROM chat_messages q
                JOIN chat_messages a ON a.user_id = q.user_id AND a.session_id = q.session_id
                    AND a.request_id = q.request_id AND a.role = 'ASSISTANT'
                WHERE q.user_id = ? AND q.session_id = ? AND q.role = 'USER'
                  AND q.id < ? AND a.id < ? AND q.status = 'COMPLETED' AND a.status = 'COMPLETED'
                  AND a.agent_clarification IS NULL AND q.reading_link IS NULL
                  AND (NOT ? OR (
                    q.spoiler_guard IS TRUE AND q.max_chunk_index <= ?
                    AND (q.max_chunk_index < ? OR CAST(? AS INTEGER) IS NULL OR q.agent_visible_chars <= ?)
                    AND EXISTS (
                      SELECT 1 FROM book_chunks c
                      WHERE c.user_id = q.user_id AND c.book_id = ? AND c.chunk_index = q.max_chunk_index
                        AND c.created_at <= q.created_at
                    )
                  ))
                ORDER BY q.id DESC LIMIT ?
                """, rs -> {
            List<HistoryMessage> messages = new ArrayList<>();
            while (rs.next()) {
                messages.addFirst(new HistoryMessage("ASSISTANT", rs.getString("answer")));
                messages.addFirst(new HistoryMessage("USER", rs.getString("question")));
            }
            return messages;
        }, scope.userId(), sessionId, beforeMessageId, beforeMessageId, scope.spoilerGuard(),
                scope.maxChunkIndex(), scope.maxChunkIndex(), scope.visibleChars(), scope.visibleChars(),
                scope.bookId(), limit / 2);
    }

    @Transactional
    public void complete(
            long userId,
            Turn turn,
            String content,
            List<EvidenceItem> cited,
            List<AgentActionProposal> actions) {
        complete(userId, turn, content, cited, actions, null, null);
    }

    @Transactional
    public void complete(long userId, Turn turn, String content, List<EvidenceItem> cited,
                         List<AgentActionProposal> actions, ReadingAgentResponseVO.TurnUsage usage,
                         ComparisonClarification pending) {
        int updated = jdbc.update("""
                UPDATE chat_messages
                SET status = 'COMPLETED', content = ?, actions = CAST(? AS jsonb), updated_at = now(),
                    agent_usage = CAST(? AS jsonb), agent_clarification = CAST(? AS jsonb)
                WHERE id = ? AND user_id = ? AND status = 'PENDING' AND agent_owner=?
                  AND agent_lease_until>clock_timestamp() AND NOT agent_cancel_requested
                """, content, actions == null || actions.isEmpty() ? null : toJson(actions),
                usage == null ? null : toJson(usage), pending == null ? null : toJson(pending), turn.answerId(), userId,owner);
        if (updated == 0) {
            if ("CANCELLING".equals(status(userId,turn.requestId()).state()))
                throw new java.util.concurrent.CancellationException("Turn cancelled");
            throw new BusinessException(409, "Agent turn is no longer pending");
        }
        for (EvidenceItem item : cited) {
            jdbc.update("""
                    INSERT INTO chat_message_citations (
                        message_id, user_id, chunk_id, note_id, reflection_id, citation_label, agent_excerpt
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, turn.answerId(), userId, item.chunkId(), item.noteId(), item.reflectionId(), item.label(),
                    item.chunkId() == null && item.noteId() == null ? null : AssistantCitationVO.from(item).excerpt());
        }
        jdbc.update("UPDATE chat_sessions SET updated_at = now() WHERE id = ? AND user_id = ?",
                turn.sessionId(), userId);
    }

    public boolean fail(long userId, Turn turn, String message) {
        return jdbc.update("""
                UPDATE chat_messages SET status = 'FAILED', error_message = left(?, 500), updated_at = now()
                WHERE id = ? AND user_id = ? AND status = 'PENDING' AND agent_owner=?
                  AND agent_lease_until>clock_timestamp()
                """, message, turn.answerId(), userId,owner) == 1;
    }

    private List<AssistantCitationVO> loadCitations(long userId, long messageId) {
        return jdbc.query("""
                SELECT c.citation_label, b.id AS book_id, b.title,
                       CASE WHEN c.note_id IS NOT NULL THEN 'NOTE'
                            WHEN c.reflection_id IS NOT NULL THEN 'REFLECTION'
                            ELSE 'PASSAGE' END AS type,
                       COALESCE(c.note_id, c.reflection_id, c.chunk_id) AS ref_id,
                       COALESCE(n.chapter_title, r.chapter_title, k.anchor_json ->> 'chapterTitle', k.chapter_title) AS chapter,
                       CASE WHEN c.note_id IS NOT NULL THEN COALESCE(c.agent_excerpt, concat_ws(E'\\n', n.quote, n.content))
                            ELSE COALESCE(r.content, c.agent_excerpt, k.content) END AS text,
                       n.cfi, COALESCE(r.spine_index, CAST(k.anchor_json ->> 'spineIndex' AS INTEGER)) AS spine
                FROM chat_message_citations c
                LEFT JOIN reading_notes n ON n.id = c.note_id AND n.user_id = c.user_id
                LEFT JOIN reading_reflections r ON r.id = c.reflection_id AND r.user_id = c.user_id
                LEFT JOIN book_chunks k ON k.id = c.chunk_id AND k.user_id = c.user_id
                JOIN books b ON b.id = COALESCE(n.book_id, r.book_id, k.book_id) AND b.user_id = c.user_id
                WHERE c.user_id = ? AND c.message_id = ?
                ORDER BY c.id
                """, (rs, i) -> {
            EvidenceItem.EvidenceType type = EvidenceItem.EvidenceType.valueOf(rs.getString("type"));
            long ref = rs.getLong("ref_id");
            EvidenceItem item = new EvidenceItem(
                    rs.getString("citation_label"), type,
                    type == EvidenceItem.EvidenceType.NOTE ? ref : null,
                    type == EvidenceItem.EvidenceType.REFLECTION ? ref : null,
                    type == EvidenceItem.EvidenceType.PASSAGE ? ref : null,
                    rs.getLong("book_id"), rs.getString("title"), rs.getString("chapter"),
                    rs.getString("text"), rs.getString("cfi"),
                    rs.getObject("spine") == null ? null : rs.getInt("spine"));
            return AssistantCitationVO.from(item);
        }, userId, messageId);
    }

    private <T> T read(String json, Class<T> type) {
        try {
            return json == null ? null : objectMapper.readValue(json, type);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize agent data", exception);
        }
    }

    private Map<Integer, ConfirmAgentProposalResponseVO> receipts(String json) {
        if (json == null) return Map.of();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to read action receipts", exception);
        }
    }

    private List<AgentActionProposal> parseActions(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (JsonProcessingException exception) {
            return List.of();
        }
    }

    private static String truncate(String text, int maxChars) {
        return text.length() <= maxChars ? text : text.substring(0, maxChars);
    }
}
