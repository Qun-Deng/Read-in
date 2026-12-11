package com.readingagent.modules.readingagent.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.assistant.model.vo.AssistantCitationVO;
import com.readingagent.modules.readingagent.model.AgentActionProposal;
import com.readingagent.modules.readingagent.model.ReadingAgentResponseVO;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import java.util.ArrayList;
import java.util.Collections;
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
            String answerStatus,
            ReadingAgentResponseVO replayResponse) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public AgentConversationStore(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public Turn startTurn(ResolvedScope scope, Long sessionId, String question) {
        long userId = scope.userId();
        UUID requestId = scope.requestId();
        String expectedSessionScope = scope.level() == ScopeLevel.LIBRARY ? "LIBRARY" : "BOOK";

        List<Turn> existing = jdbc.query("""
                SELECT q.session_id, q.id AS question_id, s.scope AS session_scope,
                       a.id AS answer_id, a.status, a.content, a.actions::text AS actions,
                       q.scope_level, q.spoiler_guard
                FROM chat_messages q
                JOIN chat_sessions s ON s.id = q.session_id AND s.user_id = q.user_id
                LEFT JOIN chat_messages a ON a.user_id = q.user_id AND a.request_id = q.request_id AND a.role = 'ASSISTANT'
                WHERE q.user_id = ? AND q.request_id = ? AND q.role = 'USER'
                """, (rs, i) -> {
            long existingSession = rs.getLong("session_id");
            long answerId = rs.getLong("answer_id");
            String status = rs.getString("status");
            String recordedScope = rs.getString("scope_level");
            Boolean recordedSpoiler = (Boolean) rs.getObject("spoiler_guard");
            ReadingAgentResponseVO replay = null;
            if ("COMPLETED".equals(status)) {
                replay = new ReadingAgentResponseVO(
                        existingSession,
                        requestId,
                        recordedScope != null ? recordedScope : scope.level().name(),
                        recordedSpoiler != null ? recordedSpoiler : scope.spoilerGuard(),
                        rs.getString("content"),
                        loadCitations(userId, answerId),
                        parseActions(rs.getString("actions")));
            }
            return new Turn(existingSession, requestId, rs.getLong("question_id"), answerId,
                    rs.getString("session_scope"), status, replay);
        }, userId, requestId);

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
                    scope_level, spoiler_guard, selection_quote
                ) VALUES (?, ?, ?, 'USER', ?, 'COMPLETED', ?, ?, ?) RETURNING id
                """, Long.class,
                resolvedSession, userId, requestId, question.strip(),
                scope.level().name(), scope.spoilerGuard(), selectionQuote);

        long answerId = jdbc.queryForObject("""
                INSERT INTO chat_messages (session_id, user_id, request_id, role, status)
                VALUES (?, ?, ?, 'ASSISTANT', 'PENDING') RETURNING id
                """, Long.class, resolvedSession, userId, requestId);

        return new Turn(resolvedSession, requestId, questionId, answerId, expectedSessionScope, "PENDING", null);
    }

    public List<HistoryMessage> history(long userId, long sessionId, long beforeMessageId, int limit) {
        List<HistoryMessage> latest = jdbc.query("""
                SELECT role, content FROM chat_messages
                WHERE user_id = ? AND session_id = ? AND id < ? AND status = 'COMPLETED'
                ORDER BY id DESC LIMIT ?
                """, (rs, i) -> new HistoryMessage(rs.getString("role"), rs.getString("content")),
                userId, sessionId, beforeMessageId, limit);
        List<HistoryMessage> ordered = new ArrayList<>(latest);
        Collections.reverse(ordered);
        return ordered;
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
                """, content, toJson(actions), turn.answerId(), userId);
        if (updated == 0) {
            throw new BusinessException(409, "Agent turn is no longer pending");
        }
        for (EvidenceItem item : cited) {
            jdbc.update("""
                    INSERT INTO chat_message_citations (
                        message_id, user_id, chunk_id, note_id, reflection_id, citation_label
                    ) VALUES (?, ?, ?, ?, ?, ?)
                    """, turn.answerId(), userId, item.chunkId(), item.noteId(), item.reflectionId(), item.label());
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
                       COALESCE(concat_ws(E'\\n', n.quote, n.content), r.content, k.content) AS text,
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

    private String toJson(List<AgentActionProposal> actions) {
        if (actions == null || actions.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(actions);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize agent actions", exception);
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
