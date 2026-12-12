package com.readingagent.modules.readingagent.service;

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
import java.util.Map;
import org.springframework.stereotype.Service;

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

    public AgentActionProposalService(
            NoteService noteService,
            ReflectionService reflectionService,
            KnowledgeLinkWriter knowledgeLinkWriter) {
        this.noteService = noteService;
        this.reflectionService = reflectionService;
        this.knowledgeLinkWriter = knowledgeLinkWriter;
    }

    public ConfirmAgentProposalResponseVO confirm(ConfirmAgentProposalRequest request) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        String type = request.type().trim().toUpperCase();
        Map<String, Object> payload = request.payload();
        return switch (type) {
            case AgentActionProposal.SAVE_ANNOTATION -> confirmAnnotation(payload);
            case AgentActionProposal.DRAFT_REFLECTION -> confirmReflection(payload);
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

    private ConfirmAgentProposalResponseVO confirmReflection(Map<String, Object> payload) {
        Long bookId = requireLong(payload, "bookId");
        String content = requireText(payload, "content", 10000);
        Integer spineIndex = optionalInteger(payload, "spineIndex");
        String chapterTitle = optionalText(payload, "chapterTitle", 255);
        var created = reflectionService.create(bookId, new CreateReflectionRequest(
                spineIndex, chapterTitle, content));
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
