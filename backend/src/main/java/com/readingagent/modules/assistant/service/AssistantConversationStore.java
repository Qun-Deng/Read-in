package com.readingagent.modules.assistant.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.assistant.model.vo.AssistantActionVO;
import com.readingagent.modules.assistant.model.vo.AssistantCitationVO;
import com.readingagent.modules.assistant.model.vo.AssistantConversationVO;
import com.readingagent.modules.assistant.model.vo.AssistantMessageVO;
import com.readingagent.modules.agent.graph.AgentRunVO.AgentRunStepVO;
import com.readingagent.modules.agent.graph.AgentTraceQueryService;
import com.readingagent.modules.assistant.model.vo.AssistantSessionVO;
import com.readingagent.modules.readingagent.model.ComparisonClarification;
import com.readingagent.modules.readingagent.model.ReadingAgentResponseVO.TurnUsage;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Library-scoped (伴读助手) conversations in the shared chat tables. */
@Service
public class AssistantConversationStore {
    static final int SESSION_LIST_LIMIT = 30;

    /** Only the transaction that inserted the question gets a questionId authorizing generation. */
    public record Turn(Long sessionId, UUID requestId, Long questionId, Long answerId,
                       String answerStatus, AssistantMessageVO answer) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private AgentTraceQueryService traceQueryService;

    @Autowired(required = false)
    public void setTraceQueryService(AgentTraceQueryService traceQueryService) {
        this.traceQueryService = traceQueryService;
    }

    public AssistantConversationStore(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public Turn startTurn(long userId, Long sessionId, UUID requestId, String question) {
        // Match the unified endpoint's short create-or-replay lock, not the lifetime of a model call.
        if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(hashtextextended(?, ?))",
                Boolean.class, requestId.toString(), userId))) {
            throw new BusinessException(409, "This question is already being answered");
        }
        List<Turn> existing = jdbc.query("""
                SELECT q.session_id, a.id AS answer_id, a.status
                FROM chat_messages q
                JOIN chat_sessions s ON s.id = q.session_id AND s.scope = 'LIBRARY'
                LEFT JOIN chat_messages a ON a.user_id = q.user_id AND a.request_id = q.request_id AND a.role = 'ASSISTANT'
                WHERE q.user_id = ? AND q.request_id = ? AND q.role = 'USER'
                """, (rs, i) -> new Turn(rs.getLong("session_id"), requestId, null,
                rs.getLong("answer_id"), rs.getString("status"), null), userId, requestId);
        if (!existing.isEmpty()) {
            Turn turn = existing.getFirst();
            AssistantMessageVO answer = "COMPLETED".equals(turn.answerStatus())
                    ? messages(userId, turn.sessionId(), turn.answerId()).getFirst() : null;
            return new Turn(turn.sessionId(), requestId, turn.questionId(), turn.answerId(), turn.answerStatus(), answer);
        }
        Long chatInUse = jdbc.queryForObject("""
                SELECT COUNT(*) FROM chat_messages WHERE user_id = ? AND request_id = ?
                """, Long.class, userId, requestId);
        if (chatInUse != null && chatInUse > 0) {
            throw new BusinessException(409, "requestId was already used for another conversation");
        }
        long session;
        if (sessionId == null) {
            session = jdbc.queryForObject("""
                    INSERT INTO chat_sessions (user_id, book_id, scope) VALUES (?, NULL, 'LIBRARY') RETURNING id
                    """, Long.class, userId);
        } else {
            int touched = jdbc.update("""
                    UPDATE chat_sessions SET updated_at = now() WHERE id = ? AND user_id = ? AND scope = 'LIBRARY'
                    """, sessionId, userId);
            if (touched == 0) {
                throw new BusinessException(404, "Conversation not found");
            }
            session = sessionId;
        }
        long questionId = jdbc.queryForObject("""
                INSERT INTO chat_messages (session_id, user_id, request_id, role, content, status)
                VALUES (?, ?, ?, 'USER', ?, 'COMPLETED') RETURNING id
                """, Long.class, session, userId, requestId, question.strip());
        long answerId = jdbc.queryForObject("""
                INSERT INTO chat_messages (session_id, user_id, request_id, role, status)
                VALUES (?, ?, ?, 'ASSISTANT', 'PENDING') RETURNING id
                """, Long.class, session, userId, requestId);
        return new Turn(session, requestId, questionId, answerId, "PENDING", null);
    }

    /** The last completed exchanges before this question, oldest first. */
    public List<HistoryMessage> history(long userId, long sessionId, long beforeMessageId, int limit) {
        List<HistoryMessage> latest = jdbc.query("""
                SELECT role, content FROM chat_messages
                WHERE user_id = ? AND session_id = ? AND id < ? AND status = 'COMPLETED'
                ORDER BY id DESC LIMIT ?
                """, (rs, i) -> new HistoryMessage(rs.getString("role"), rs.getString("content")),
                userId, sessionId, beforeMessageId, limit);
        List<HistoryMessage> ordered = new ArrayList<>(latest);
        java.util.Collections.reverse(ordered);
        return ordered;
    }

    @Transactional
    public void complete(long userId, Turn turn, String content, List<EvidenceItem> cited, List<AssistantActionVO> actions) {
        int updated = jdbc.update("""
                UPDATE chat_messages SET status = 'COMPLETED', content = ?, actions = CAST(? AS jsonb), updated_at = now()
                WHERE id = ? AND user_id = ? AND status = 'PENDING'
                """, content, json(actions), turn.answerId(), userId);
        if (updated == 0) {
            throw new BusinessException(409, "Assistant turn is no longer pending");
        }
        for (EvidenceItem item : cited) {
            jdbc.update("""
                    INSERT INTO chat_message_citations (message_id, user_id, chunk_id, note_id, reflection_id, citation_label)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, turn.answerId(), userId, item.chunkId(), item.noteId(), item.reflectionId(), item.label());
        }
        jdbc.update("UPDATE chat_sessions SET updated_at = now() WHERE id = ? AND user_id = ?", turn.sessionId(), userId);
    }

    public void fail(long userId, Turn turn, String message) {
        jdbc.update("""
                UPDATE chat_messages SET status = 'FAILED', error_message = left(?, 500), updated_at = now()
                WHERE id = ? AND user_id = ? AND status = 'PENDING'
                """, message, turn.answerId(), userId);
    }

    public List<AssistantSessionVO> sessions(long userId) {
        return jdbc.query("""
                SELECT s.id, s.title, s.created_at, s.updated_at,
                       (SELECT q.content FROM chat_messages q WHERE q.session_id = s.id AND q.role = 'USER'
                        ORDER BY q.id LIMIT 1) AS preview,
                       (SELECT COUNT(*) FROM chat_messages q WHERE q.session_id = s.id AND q.role = 'USER') AS questions
                FROM chat_sessions s
                WHERE s.user_id = ? AND s.scope = 'LIBRARY'
                ORDER BY s.updated_at DESC, s.id DESC
                LIMIT ?
                """, (rs, i) -> new AssistantSessionVO(rs.getLong("id"), rs.getString("title"), rs.getString("preview"),
                rs.getInt("questions"), rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class)), userId, SESSION_LIST_LIMIT);
    }

    public AssistantConversationVO conversation(long userId, long sessionId) {
        List<AssistantConversationVO> found = jdbc.query("""
                SELECT id, title, created_at, updated_at FROM chat_sessions WHERE id = ? AND user_id = ? AND scope = 'LIBRARY'
                """, (rs, i) -> new AssistantConversationVO(rs.getLong("id"), rs.getString("title"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getObject("updated_at", OffsetDateTime.class),
                List.of()), sessionId, userId);
        if (found.isEmpty()) {
            throw new BusinessException(404, "Conversation not found");
        }
        AssistantConversationVO session = found.getFirst();
        return new AssistantConversationVO(session.id(), session.title(), session.createdAt(), session.updatedAt(),
                messages(userId, sessionId, null));
    }

    public boolean hasTitle(long userId, long sessionId) {
        List<String> titles = jdbc.query("""
                SELECT title FROM chat_sessions WHERE id = ? AND user_id = ? AND scope = 'LIBRARY'
                """, (rs, i) -> rs.getString("title"), sessionId, userId);
        return titles.isEmpty() || (titles.getFirst() != null && !titles.getFirst().isBlank());
    }

    public boolean setTitleIfAbsent(long userId, long sessionId, String title) {
        String normalized = title == null ? "" : title.strip();
        if (normalized.isEmpty()) {
            return false;
        }
        if (normalized.length() > 100) {
            normalized = normalized.substring(0, 100).strip();
        }
        int updated = jdbc.update("""
                UPDATE chat_sessions SET title = ?
                WHERE id = ? AND user_id = ? AND scope = 'LIBRARY' AND title IS NULL
                """, normalized, sessionId, userId);
        return updated > 0;
    }

    @Transactional
    public AssistantSessionVO renameSession(long userId, long sessionId, String title) {
        String normalized = title == null ? "" : title.strip();
        if (normalized.isEmpty() || normalized.length() > 100) {
            throw new BusinessException(400, "title must be between 1 and 100 characters");
        }
        int updated = jdbc.update("""
                UPDATE chat_sessions SET title = ?
                WHERE id = ? AND user_id = ? AND scope = 'LIBRARY'
                """, normalized, sessionId, userId);
        if (updated == 0) {
            throw new BusinessException(404, "Conversation not found");
        }
        return jdbc.queryForObject("""
                SELECT s.id, s.title, s.created_at, s.updated_at,
                       (SELECT q.content FROM chat_messages q WHERE q.session_id = s.id AND q.role = 'USER'
                        ORDER BY q.id LIMIT 1) AS preview,
                       (SELECT COUNT(*) FROM chat_messages q WHERE q.session_id = s.id AND q.role = 'USER') AS questions
                FROM chat_sessions s
                WHERE s.id = ? AND s.user_id = ? AND s.scope = 'LIBRARY'
                """, (rs, i) -> new AssistantSessionVO(rs.getLong("id"), rs.getString("title"), rs.getString("preview"),
                rs.getInt("questions"), rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class)), sessionId, userId);
    }

    @Transactional
    public void deleteSession(long userId, long sessionId) {
        int deleted = jdbc.update("""
                DELETE FROM chat_sessions WHERE id = ? AND user_id = ? AND scope = 'LIBRARY'
                """, sessionId, userId);
        if (deleted == 0) {
            throw new BusinessException(404, "Conversation not found");
        }
    }

    private List<AssistantMessageVO> messages(long userId, long sessionId, Long onlyMessageId) {
        Map<Long, List<AssistantCitationVO>> citations = new LinkedHashMap<>();
        jdbc.query("""
                SELECT c.message_id, c.citation_label, b.id AS book_id, b.title,
                       CASE WHEN c.note_id IS NOT NULL THEN 'NOTE' WHEN c.reflection_id IS NOT NULL THEN 'REFLECTION'
                            ELSE 'PASSAGE' END AS type,
                       COALESCE(c.note_id, c.reflection_id, c.chunk_id) AS ref_id,
                       COALESCE(n.chapter_title, r.chapter_title, k.anchor_json ->> 'chapterTitle', k.chapter_title) AS chapter,
                       CASE WHEN c.note_id IS NOT NULL THEN COALESCE(c.agent_excerpt, concat_ws(E'\\n', n.quote, n.content))
                            ELSE COALESCE(r.content, c.agent_excerpt, k.content) END AS text,
                       n.cfi, COALESCE(r.spine_index, CAST(k.anchor_json ->> 'spineIndex' AS INTEGER)) AS spine
                FROM chat_message_citations c
                JOIN chat_messages m ON m.id = c.message_id
                LEFT JOIN reading_notes n ON n.id = c.note_id
                LEFT JOIN reading_reflections r ON r.id = c.reflection_id
                LEFT JOIN book_chunks k ON k.id = c.chunk_id
                JOIN books b ON b.id = COALESCE(n.book_id, r.book_id, k.book_id)
                WHERE c.user_id = ? AND m.session_id = ?
                ORDER BY c.message_id, c.id
                """, rs -> {
            EvidenceItem.EvidenceType type = EvidenceItem.EvidenceType.valueOf(rs.getString("type"));
            long ref = rs.getLong("ref_id");
            EvidenceItem item = new EvidenceItem(rs.getString("citation_label"), type,
                    type == EvidenceItem.EvidenceType.NOTE ? ref : null,
                    type == EvidenceItem.EvidenceType.REFLECTION ? ref : null,
                    type == EvidenceItem.EvidenceType.PASSAGE ? ref : null,
                    rs.getLong("book_id"), rs.getString("title"), rs.getString("chapter"), rs.getString("text"),
                    rs.getString("cfi"), rs.getObject("spine") == null ? null : rs.getInt("spine"));
            citations.computeIfAbsent(rs.getLong("message_id"), key -> new ArrayList<>()).add(AssistantCitationVO.from(item));
        }, userId, sessionId);
        Map<UUID, List<AgentRunStepVO>> steps = traceQueryService == null
                ? Map.of() : traceQueryService.stepsByRequest(userId, sessionId);
        return jdbc.query("""
                SELECT id, request_id, role, content, status, created_at, actions::text AS actions, agent_usage,
                       CASE WHEN updated_at > now() - interval '15 minutes' AND id = max(id) OVER ()
                            THEN agent_clarification END AS pending
                FROM chat_messages
                WHERE user_id = ? AND session_id = ? AND (CAST(? AS BIGINT) IS NULL OR id = ?)
                ORDER BY id
                """, (rs, i) -> {
            String role = rs.getString("role");
            UUID requestId = rs.getObject("request_id", UUID.class);
            var pending = read(rs.getString("pending"), ComparisonClarification.class);
            return new AssistantMessageVO(rs.getLong("id"), requestId,
                    role, rs.getString("content"), rs.getString("status"),
                    rs.getObject("created_at", OffsetDateTime.class),
                    citations.getOrDefault(rs.getLong("id"), List.of()), actions(rs.getString("actions")),
                    "ASSISTANT".equals(role) ? steps.getOrDefault(requestId, List.of()) : List.of(),
                    read(rs.getString("agent_usage"), TurnUsage.class),
                    pending == null ? List.of() : pending.choices());
        }, userId, sessionId, onlyMessageId, onlyMessageId);
    }

    private <T> T read(String json, Class<T> type) {
        try {
            return json == null ? null : objectMapper.readValue(json, type);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private String json(List<AssistantActionVO> actions) {
        if (actions == null || actions.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(actions);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private List<AssistantActionVO> actions(String json) {
        if (json == null) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (JsonProcessingException exception) {
            return List.of();
        }
    }
}
