package com.readingagent.modules.readingagent.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.graph.link.KnowledgeLinkWriter;
import com.readingagent.modules.note.model.NoteColor;
import com.readingagent.modules.note.model.dto.CreateNoteRequest;
import com.readingagent.modules.note.model.dto.UpdateNoteRequest;
import com.readingagent.modules.note.service.NoteService;
import com.readingagent.modules.readingagent.model.AgentActionProposal;
import com.readingagent.modules.readingagent.model.ConfirmAgentProposalRequest;
import com.readingagent.modules.readingagent.model.ConfirmAgentProposalResponseVO;
import com.readingagent.modules.reflection.model.dto.CreateReflectionRequest;
import com.readingagent.modules.reflection.service.ReflectionService;
import com.readingagent.modules.reflection.service.ReflectionOriginService;
import java.util.Map;
import java.util.Locale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Executes reader-confirmed Human-in-the-Loop proposals emitted by the Reading Agent
 * ({@code SAVE_ANNOTATION}, {@code DRAFT_REFLECTION}, {@code GRAPH_LINK}).
 * Every write path delegates to the existing domain services so ownership, outbox events,
 * and knowledge-graph indexing invariants stay intact.
 */
@Service
public class AgentActionProposalService {
    private final NoteService noteService;
    private final ReflectionService reflectionService;
    private final KnowledgeLinkWriter knowledgeLinkWriter;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final AgentConversationStore conversations;
    private final ReflectionOriginService origins;

    public AgentActionProposalService(
            NoteService noteService,
            ReflectionService reflectionService,
            KnowledgeLinkWriter knowledgeLinkWriter,
            JdbcTemplate jdbc, ObjectMapper json, AgentConversationStore conversations, ReflectionOriginService origins) {
        this.origins = origins;
        this.noteService = noteService;
        this.reflectionService = reflectionService;
        this.knowledgeLinkWriter = knowledgeLinkWriter;
        this.jdbc = jdbc;
        this.json = json;
        this.conversations = conversations;
    }

    @Transactional
    public ConfirmAgentProposalResponseVO confirm(ConfirmAgentProposalRequest request) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        String type = request.type().trim().toUpperCase(Locale.ROOT);
        boolean linked = Boolean.TRUE.equals(request.payload().get("linked"));
        if (request.editedContent() != null && (!AgentActionProposal.DRAFT_REFLECTION.equals(type)
                || request.requestId() == null || request.editedContent().isBlank())) {
            throw new BusinessException(400, "只能修改已标识的札记草稿正文");
        }
        // Older clients did not send the originating message. Never deduplicate by text alone.
        if (!linked && request.requestId() == null && request.actionIndex() == null) {
            return apply(userId, type, request, null);
        }
        Integer index = request.actionIndex();
        if (request.requestId() == null || index == null || index < 0) {
            throw new BusinessException(400, "需要完整的提案标识");
        }
        record Card(long answerId, String receipt) {}
        try {
            // Lock the answer, then commit the domain write, outbox event and receipt together.
            var cards = jdbc.query("""
                    SELECT id, (agent_action_receipts -> CAST(? AS text))::text AS receipt
                    FROM chat_messages
                    WHERE user_id = ? AND request_id = ? AND role = 'ASSISTANT' AND status = 'COMPLETED'
                      AND actions -> CAST(? AS int) ->> 'type' = ?
                      AND actions -> CAST(? AS int) -> 'payload' = CAST(? AS jsonb)
                    FOR UPDATE
                    """, (rs, i) -> new Card(rs.getLong("id"), rs.getString("receipt")),
                    index, userId, request.requestId(), index, type, index, json.writeValueAsString(request.payload()));
            if (cards.isEmpty()) throw new BusinessException(409, "提案不存在或内容已变化");
            Card card = cards.getFirst();
            if (card.receipt() != null) return json.readValue(card.receipt(), ConfirmAgentProposalResponseVO.class);
            if (linked) conversations.requireActiveDraft(userId, card.answerId());
            var result = apply(userId, type, request, card.answerId());
            jdbc.update("""
                    UPDATE chat_messages SET agent_action_receipts = COALESCE(agent_action_receipts, '{}'::jsonb)
                        || jsonb_build_object(CAST(? AS text), CAST(? AS jsonb))
                    WHERE id = ? AND user_id = ?
                    """, index, json.writeValueAsString(result), card.answerId(), userId);
            return result;
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Unable to process action receipt", error);
        }
    }

    private ConfirmAgentProposalResponseVO apply(Long userId, String type, ConfirmAgentProposalRequest request, Long answerId) {
        var payload = request.payload();
        return switch (type) {
            case AgentActionProposal.SAVE_ANNOTATION -> confirmAnnotation(payload);
            case AgentActionProposal.DRAFT_REFLECTION -> confirmReflection(request, answerId);
            case AgentActionProposal.GRAPH_LINK -> confirmGraphLink(userId, payload);
            default -> throw new BusinessException("Unsupported agent proposal type: " + type);
        };
    }

    private ConfirmAgentProposalResponseVO confirmAnnotation(Map<String, Object> payload) {
        String content = requireText(payload, "content", 10000);
        Long noteId = optionalLong(payload, "noteId");
        if (noteId != null) {
            var updated = noteService.updateNote(noteId, new UpdateNoteRequest(content, null));
            return new ConfirmAgentProposalResponseVO(
                    AgentActionProposal.SAVE_ANNOTATION, updated.id(), "批注已保存到对应划线");
        }
        Long bookId = requireLong(payload, "bookId");
        String cfi = requireText(payload, "cfi", 2048);
        String quote = requireText(payload, "quote", 10000);
        String chapterTitle = optionalText(payload, "chapterTitle", 255);
        var created = noteService.createNote(bookId, new CreateNoteRequest(
                cfi, quote, chapterTitle, content, NoteColor.YELLOW));
        return new ConfirmAgentProposalResponseVO(
                AgentActionProposal.SAVE_ANNOTATION, created.id(), "已保存为划线批注");
    }

    private ConfirmAgentProposalResponseVO confirmReflection(ConfirmAgentProposalRequest request, Long answerId) {
        var payload = request.payload();
        Long bookId = requireLong(payload, "bookId");
        String content = requireText(payload, "content", 10000);
        Integer spineIndex = optionalInteger(payload, "spineIndex");
        String chapterTitle = optionalText(payload, "chapterTitle", 255);
        var created = reflectionService.create(bookId, new CreateReflectionRequest(
                spineIndex, chapterTitle, request.editedContent() == null ? content : request.editedContent()));
        if (answerId != null) {
            origins.attach(created, answerId, request.requestId(), null, Boolean.TRUE.equals(payload.get("linked")));
        }
        return new ConfirmAgentProposalResponseVO(
                AgentActionProposal.DRAFT_REFLECTION, created.id(), "读后札记已保存");
    }

    private ConfirmAgentProposalResponseVO confirmGraphLink(long userId, Map<String, Object> payload) {
        Long sourceNoteId = requireLong(payload, "sourceNoteId");
        Long targetNoteId = optionalLong(payload, "targetNoteId");
        Long targetChunkId = optionalLong(payload, "targetChunkId");
        String relationType = requireText(payload, "relationType", 32);
        String explanation = requireText(payload, "explanation", 500);
        Long linkId = knowledgeLinkWriter.writeManual(
                userId, sourceNoteId, targetNoteId, targetChunkId, relationType, explanation);
        return new ConfirmAgentProposalResponseVO(
                AgentActionProposal.GRAPH_LINK, linkId, "跨书关联已写入知识图谱");
    }

    private static Long requireLong(Map<String, Object> payload, String key) {
        Long value = optionalLong(payload, key);
        if (value == null || value <= 0) {
            throw new BusinessException(key + " is required");
        }
        return value;
    }

    private static Long optionalLong(Map<String, Object> payload, String key) {
        Object raw = payload.get(key);
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number number) {
            return number.longValue();
        }
        if (raw instanceof String text && !text.isBlank()) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                throw new BusinessException(key + " must be a valid integer");
            }
        }
        throw new BusinessException(key + " must be a valid integer");
    }

    private static Integer optionalInteger(Map<String, Object> payload, String key) {
        Long value = optionalLong(payload, key);
        if (value == null) {
            return null;
        }
        if (value < 0 || value > Integer.MAX_VALUE) {
            throw new BusinessException(key + " is out of range");
        }
        return value.intValue();
    }

    private static String requireText(Map<String, Object> payload, String key, int maxLen) {
        String value = optionalText(payload, key, maxLen);
        if (value == null || value.isBlank()) {
            throw new BusinessException(key + " is required");
        }
        return value;
    }

    private static String optionalText(Map<String, Object> payload, String key, int maxLen) {
        Object raw = payload.get(key);
        if (raw == null) {
            return null;
        }
        String text = raw.toString().strip();
        if (text.isEmpty()) {
            return null;
        }
        return text.length() <= maxLen ? text : text.substring(0, maxLen);
    }
}
