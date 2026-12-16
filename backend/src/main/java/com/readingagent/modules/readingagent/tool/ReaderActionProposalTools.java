package com.readingagent.modules.readingagent.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.plan.replan.PlanReplanService;
import com.readingagent.modules.readingagent.context.EvidenceRegistry;
import com.readingagent.modules.readingagent.model.AgentActionProposal;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Native Spring AI 1.1 Human-in-the-Loop action proposal tools.
 * Every write-oriented intent produces a validated confirmation card in {@link EvidenceRegistry}
 * without silently mutating user notes, reflections, graph links or reading plans.
 */
@Component
public class ReaderActionProposalTools {
    private static final Set<String> ALLOWED_RELATIONS = Set.of("COMPLEMENT", "CONTRAST", "EXTENDS");

    private final JdbcTemplate jdbc;
    private final Optional<PlanReplanService> replanService;

    public ReaderActionProposalTools(JdbcTemplate jdbc, Optional<PlanReplanService> replanService) {
        this.jdbc = jdbc;
        this.replanService = replanService == null ? Optional.empty() : replanService;
    }

    @Tool(name = "propose_note_or_reflection",
            description = "Propose saving a reading insight as an annotation on a highlight (SAVE_ANNOTATION) "
                    + "or drafting a chapter/book reflection (DRAFT_REFLECTION) for reader confirmation.")
    public String proposeNoteOrReflection(
            @ToolParam(description = "SAVE_ANNOTATION or DRAFT_REFLECTION") String mode,
            @ToolParam(required = false, description = "Target book ID (locked to active book when reading)") Long bookId,
            @ToolParam(required = false, description = "Existing highlight note ID when mode=SAVE_ANNOTATION") Long noteId,
            @ToolParam(required = false, description = "Optional chapter spine index for reflection") Integer spineIndex,
            @ToolParam(description = "Drafted annotation or reflection text") String content,
            ToolContext toolContext) {
        ResolvedScope scope = AgentToolContextKeys.requireScope(toolContext);
        EvidenceRegistry registry = AgentToolContextKeys.requireRegistry(toolContext);
        Long effectiveBookId = AgentToolContextKeys.enforceBookId(scope, bookId);
        String trimmedContent = content == null ? "" : content.strip();
        if (effectiveBookId == null || trimmedContent.isEmpty()) {
            return "Proposal rejected: bookId and non-blank content are required.";
        }
        String normalizedMode = mode != null && "SAVE_ANNOTATION".equalsIgnoreCase(mode.trim())
                ? AgentActionProposal.SAVE_ANNOTATION
                : AgentActionProposal.DRAFT_REFLECTION;
        if (scope.chapterOnly() && (scope.hasNoVerifiedText() || noteId != null
                || (spineIndex != null && !spineIndex.equals(scope.spineIndex()))
                || AgentActionProposal.SAVE_ANNOTATION.equals(normalizedMode))) {
            return "Proposal rejected: no verified target in this chapter.";
        }

        Integer ownedBook = jdbc.queryForObject(
                "SELECT COUNT(*) FROM books WHERE id = ? AND user_id = ?", Integer.class, effectiveBookId, scope.userId());
        if (ownedBook == null || ownedBook == 0) {
            return "Proposal rejected: target book is not owned by the active reader.";
        }
        if (noteId != null) {
            Integer ownedNote = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM reading_notes WHERE id = ? AND user_id = ? AND book_id = ?",
                    Integer.class, noteId, scope.userId(), effectiveBookId);
            if (ownedNote == null || ownedNote == 0) {
                return "Proposal rejected: target highlight note was not found.";
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("bookId", effectiveBookId);
        if (noteId != null) {
            payload.put("noteId", noteId);
        } else if (AgentActionProposal.SAVE_ANNOTATION.equals(normalizedMode)
                && scope.selection() != null
                && scope.selection().cfi() != null && !scope.selection().cfi().isBlank()
                && scope.selection().quote() != null && !scope.selection().quote().isBlank()) {
            payload.put("cfi", scope.selection().cfi());
            payload.put("quote", truncate(scope.selection().quote(), 2000));
        }
        if (spineIndex != null && spineIndex >= 1) {
            payload.put("spineIndex", spineIndex);
        } else if (scope.spineIndex() != null) {
            payload.put("spineIndex", scope.spineIndex());
        }
        payload.put("content", truncate(trimmedContent, 2000));

        String summary = AgentActionProposal.SAVE_ANNOTATION.equals(normalizedMode)
                ? "保存为划线批注：" + truncate(trimmedContent, 80)
                : "生成读后札记草稿：" + truncate(trimmedContent, 80);
        registry.addAction(AgentActionProposal.of(normalizedMode, null, summary, payload));
        registry.addFact("已生成待确认卡片（" + normalizedMode + "），等待读者确认后写入。");
        return "Confirmation card prepared (" + normalizedMode + "). Remind the reader to review and confirm it.";
    }

    @Tool(name = "propose_graph_link",
            description = "Propose adding a COMPLEMENT, CONTRAST, or EXTENDS link between a reader note and "
                    + "another note or book passage in the knowledge graph, awaiting reader confirmation.")
    public String proposeGraphLink(
            @ToolParam(description = "Source reading note ID") Long sourceNoteId,
            @ToolParam(required = false, description = "Target reading note ID (provide targetNoteId or targetChunkId)") Long targetNoteId,
            @ToolParam(required = false, description = "Target book chunk ID (provide targetNoteId or targetChunkId)") Long targetChunkId,
            @ToolParam(description = "COMPLEMENT, CONTRAST, or EXTENDS") String relationType,
            @ToolParam(description = "Concise explanation of the conceptual connection") String explanation,
            ToolContext toolContext) {
        ResolvedScope scope = AgentToolContextKeys.requireScope(toolContext);
        EvidenceRegistry registry = AgentToolContextKeys.requireRegistry(toolContext);

        String normalizedRelation = relationType == null ? "" : relationType.trim().toUpperCase();
        String trimmedExplanation = explanation == null ? "" : explanation.strip();
        if (sourceNoteId == null || (targetNoteId == null && targetChunkId == null)
                || !ALLOWED_RELATIONS.contains(normalizedRelation) || trimmedExplanation.isEmpty()) {
            return "Proposal rejected: valid sourceNoteId, targetNoteId/targetChunkId, relationType, and explanation are required.";
        }
        Integer sourceOwned = jdbc.queryForObject(
                "SELECT COUNT(*) FROM reading_notes WHERE id = ? AND user_id = ?",
                Integer.class, sourceNoteId, scope.userId());
        if (sourceOwned == null || sourceOwned == 0) {
            return "Proposal rejected: source note is not owned by the active reader.";
        }
        if (targetNoteId != null) {
            Integer targetOwned = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM reading_notes WHERE id = ? AND user_id = ?",
                    Integer.class, targetNoteId, scope.userId());
            if (targetOwned == null || targetOwned == 0) {
                return "Proposal rejected: target note is not owned by the active reader.";
            }
        } else {
            Integer chunkOwned = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM book_chunks WHERE id = ? AND user_id = ?",
                    Integer.class, targetChunkId, scope.userId());
            if (chunkOwned == null || chunkOwned == 0) {
                return "Proposal rejected: target passage is not owned by the active reader.";
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sourceNoteId", sourceNoteId);
        if (targetNoteId != null) {
            payload.put("targetNoteId", targetNoteId);
        }
        if (targetChunkId != null) {
            payload.put("targetChunkId", targetChunkId);
        }
        payload.put("relationType", normalizedRelation);
        payload.put("explanation", truncate(trimmedExplanation, 500));

        String summary = "提议新增图谱关联（" + normalizedRelation + "）：" + truncate(trimmedExplanation, 80);
        registry.addAction(AgentActionProposal.of(AgentActionProposal.GRAPH_LINK, null, summary, payload));
        registry.addFact("已生成图谱关联待确认卡片，等待读者确认后写入互文图谱。");
        return "Graph link proposal prepared for confirmation.";
    }

    @Tool(name = "propose_plan_adjustment",
            description = "Generate a reading plan adjustment proposal awaiting reader confirmation when the "
                    + "reader wants to adjust their daily reading minutes or pace.")
    public String proposePlanAdjustment(
            @ToolParam(required = false, description = "Optional desired daily reading minutes") Integer targetDailyMinutes,
            @ToolParam(required = false, description = "Short reason for the adjustment") String reason,
            ToolContext toolContext) {
        ResolvedScope scope = AgentToolContextKeys.requireScope(toolContext);
        EvidenceRegistry registry = AgentToolContextKeys.requireRegistry(toolContext);
        if (replanService.isEmpty()) {
            return "Reading plan service is not available.";
        }
        UUID proposalRequestId = UUID.nameUUIDFromBytes(
                ("reading-agent-replan:" + scope.requestId()).getBytes(StandardCharsets.UTF_8));
        return UserContext.callAs(scope.userId(), () -> {
            try {
                var proposal = replanService.get().proposeAdjusted(proposalRequestId, targetDailyMinutes);
                Map<String, Object> payload = new LinkedHashMap<>();
                if (targetDailyMinutes != null && targetDailyMinutes > 0) {
                    payload.put("requestedDailyMinutes", targetDailyMinutes);
                }
                if (reason != null && !reason.isBlank()) {
                    payload.put("reason", truncate(reason.strip(), 200));
                }
                registry.addAction(AgentActionProposal.of(
                        AgentActionProposal.PLAN_PROPOSAL, proposal.id(), proposal.explanation(), payload));
                registry.addFact("已生成一份阅读计划调整建议，等待读者确认："
                        + (proposal.explanation() == null ? "" : proposal.explanation()));
                return "Plan adjustment proposal #" + proposal.id() + " created and awaiting reader confirmation.";
            } catch (BusinessException exception) {
                String friendlyReason = localizePlanError(exception.getMessage());
                registry.addFact(friendlyReason);
                return friendlyReason;
            }
        });
    }

    private static String localizePlanError(String rawMessage) {
        if (rawMessage == null || rawMessage.isBlank()) {
            return "当前暂时无法生成阅读计划调整建议，请到「阅读进程」页面查看。";
        }
        String lower = rawMessage.toLowerCase();
        if (lower.contains("no active reading plan")) {
            return "当前还没有生效中的阅读计划，暂时无法直接调整节奏；请先前往「阅读进程」页面创建一份阅读计划，之后我随时可以帮你微调每日时长。";
        }
        if (lower.contains("no eligible")) {
            return "当前书架上暂无可纳入计划的已解析书目，请先上传并等待书籍解析完成。";
        }
        return "当前无法生成阅读计划调整建议：" + rawMessage;
    }

    private static String truncate(String text, int maxChars) {
        return text.length() <= maxChars ? text : text.substring(0, maxChars);
    }
}
