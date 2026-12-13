package com.readingagent.modules.readingagent.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.assistant.model.vo.AssistantCitationVO;
import com.readingagent.modules.readingagent.model.AgentActionProposal;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ReadingAgentResponseVO;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import java.util.ArrayList;
import java.util.List;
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
            ReadingAgentResponseVO replayResponse) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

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

        // Serialize only the short create-or-replay transaction, never a model invocation.
        Boolean claimed = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(hashtextextended(?, ?))",
                Boolean.class, requestId.toString(), userId);
        if (!Boolean.TRUE.equals(claimed)) {
            throw new BusinessException(409, "This question is already being answered");
        }
        // A retry after the meta event can legitimately supply the newly assigned session ID.
        String fingerprintInput = toJson(new Object[] {question, request.intentHint(), request.effectiveScope(),
                scope.maxChunkIndex(), scope.zoneId().getId()});
        List<Turn> existing = jdbc.query("""
                SELECT q.session_id, q.id AS question_id, s.scope AS session_scope,
                       a.id AS answer_id, a.status, a.content, a.actions::text AS actions,
                       q.agent_request_hash = sha256(convert_to(?, 'UTF8')) AS matches_request
                FROM chat_messages q
                JOIN chat_sessions s ON s.id = q.session_id AND s.user_id = q.user_id
                LEFT JOIN chat_messages a ON a.user_id = q.user_id AND a.request_id = q.request_id AND a.role = 'ASSISTANT'
                WHERE q.user_id = ? AND q.request_id = ? AND q.role = 'USER'
                """, (rs, i) -> {
            long existingSession = rs.getLong("session_id");
            if (!rs.getBoolean("matches_request") || (sessionId != null && sessionId != existingSession)) {
                throw new BusinessException(409, "Request ID belongs to a different reading context");
            }
            long answerId = rs.getLong("answer_id");
            if (!"COMPLETED".equals(rs.getString("status"))) {
                throw new BusinessException(409, "Request already exists and cannot be replayed");
            }
            ReadingAgentResponseVO replay = new ReadingAgentResponseVO(
                    existingSession, requestId, scope.level().name(), scope.spoilerGuard(),
                    rs.getString("content"), loadCitations(userId, answerId), parseActions(rs.getString("actions")));
            return new Turn(existingSession, requestId, rs.getLong("question_id"), answerId,
                    rs.getString("session_scope"), replay);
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

        String selectionQuote = scope.selection() == null || scope.selection().quote() == null
                ? null
                : truncate(scope.selection().quote().strip(), 2000);

        long questionId = jdbc.queryForObject("""
                INSERT INTO chat_messages (
                    session_id, user_id, request_id, role, content, status,
                    scope_level, spoiler_guard, selection_quote, max_chunk_index, agent_request_hash
                ) VALUES (?, ?, ?, 'USER', ?, 'COMPLETED', ?, ?, ?, ?, sha256(convert_to(?, 'UTF8'))) RETURNING id
                """, Long.class,
                resolvedSession, userId, requestId, question,
                scope.level().name(), scope.spoilerGuard(), selectionQuote, scope.maxChunkIndex(), fingerprintInput);

        long answerId = jdbc.queryForObject("""
                INSERT INTO chat_messages (session_id, user_id, request_id, role, status)
                VALUES (?, ?, ?, 'ASSISTANT', 'PENDING') RETURNING id
                """, Long.class, resolvedSession, userId, requestId);

        return new Turn(resolvedSession, requestId, questionId, answerId, expectedSessionScope, null);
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
                  AND (NOT ? OR (
                    q.spoiler_guard IS TRUE AND q.max_chunk_index <= ?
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
                scope.maxChunkIndex(), scope.bookId(), limit / 2);
    }

    @Transactional
    public void complete(
            long userId,
            Turn turn,
            String content,
            List<EvidenceItem> cited,
            List<AgentActionProposal> actions) {
        int updated = jdbc.update("""
                UPDATE chat_messages
                SET status = 'COMPLETED', content = ?, actions = CAST(? AS jsonb), updated_at = now()
                WHERE id = ? AND user_id = ? AND status = 'PENDING'
                """, content, actions == null || actions.isEmpty() ? null : toJson(actions), turn.answerId(), userId);
        if (updated == 0) {
            throw new BusinessException(409, "Agent turn is no longer pending");
        }
        for (EvidenceItem item : cited) {
            jdbc.update("""
                    INSERT INTO chat_message_citations (
                        message_id, user_id, chunk_id, note_id, reflection_id, citation_label, agent_excerpt
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, turn.answerId(), userId, item.chunkId(), item.noteId(), item.reflectionId(), item.label(),
                    item.chunkId() == null ? null : AssistantCitationVO.from(item).excerpt());
        }
        jdbc.update("UPDATE chat_sessions SET updated_at = now() WHERE id = ? AND user_id = ?",
                turn.sessionId(), userId);
    }

    public void fail(long userId, Turn turn, String message) {
        jdbc.update("""
                UPDATE chat_messages SET status = 'FAILED', error_message = left(?, 500), updated_at = now()
                WHERE id = ? AND user_id = ? AND status = 'PENDING'
                """, message, turn.answerId(), userId);
    }

    private List<AssistantCitationVO> loadCitations(long userId, long messageId) {
        return jdbc.query("""
                SELECT c.citation_label, b.id AS book_id, b.title,
                       CASE WHEN c.note_id IS NOT NULL THEN 'NOTE'
                            WHEN c.reflection_id IS NOT NULL THEN 'REFLECTION'
                            ELSE 'PASSAGE' END AS type,
                       COALESCE(c.note_id, c.reflection_id, c.chunk_id) AS ref_id,
                       COALESCE(n.chapter_title, r.chapter_title, k.anchor_json ->> 'chapterTitle', k.chapter_title) AS chapter,
                       CASE WHEN c.note_id IS NOT NULL THEN concat_ws(E'\\n', n.quote, n.content)
                            ELSE COALESCE(r.content, c.agent_excerpt, k.content) END AS text,
                       n.cfi, COALESCE(r.spine_index, CAST(k.anchor_json ->> 'spineIndex' AS INTEGER)) AS spine
                FROM chat_message_citations c
                LEFT JOIN reading_notes n ON n.id = c.note_id
                LEFT JOIN reading_reflections r ON r.id = c.reflection_id
                LEFT JOIN book_chunks k ON k.id = c.chunk_id
                JOIN books b ON b.id = COALESCE(n.book_id, r.book_id, k.book_id)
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

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize agent data", exception);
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
