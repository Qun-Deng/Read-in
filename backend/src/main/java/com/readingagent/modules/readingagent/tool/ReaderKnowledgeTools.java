package com.readingagent.modules.readingagent.tool;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.note.model.NoteColor;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.assistant.model.ToolResult;
import com.readingagent.modules.assistant.tool.ConceptGraphTool;
import com.readingagent.modules.assistant.tool.LibraryNoteSearchTool;
import com.readingagent.modules.assistant.tool.ReadingOverviewTool;
import com.readingagent.modules.readingagent.context.EvidenceRegistry;
import com.readingagent.modules.readingagent.context.EvidenceRegistry.RegisteredEvidence;
import com.readingagent.modules.readingagent.context.SpoilerBoundary;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Native Spring AI 1.1 reader-knowledge tools: personal notes/reflections lookup (both search and
 * full book/chapter pull for curation or quizzes), knowledge-graph exploration, and reading state.
 */
@Component
public class ReaderKnowledgeTools {
    public static final String SEARCH_NOTES = "search_notes_and_reflections";
    private final LibraryNoteSearchTool libraryNoteSearchTool;
    private final ConceptGraphTool conceptGraphTool;
    private final ReadingOverviewTool readingOverviewTool;
    private final JdbcTemplate jdbc;

    public ReaderKnowledgeTools(
            LibraryNoteSearchTool libraryNoteSearchTool,
            ConceptGraphTool conceptGraphTool,
            ReadingOverviewTool readingOverviewTool,
            JdbcTemplate jdbc) {
        this.libraryNoteSearchTool = libraryNoteSearchTool;
        this.conceptGraphTool = conceptGraphTool;
        this.readingOverviewTool = readingOverviewTool;
        this.jdbc = jdbc;
    }

    @Tool(name = SEARCH_NOTES,
            description = "严禁用于纯时代背景、作者生平、通识概念或剧情问题。仅当读者明确提及自己的划线、摘抄、批注、笔记、札记，"
                    + "或要求整理札记、复盘、出题时调用。bookNotes=0 时不要调用。"
                    + "按关键词查个人记录；在单书范围或指定 bookId 时可留空 query 列出该书的划线与札记。")
    public String searchNotesAndReflections(
            @ToolParam(required = false, description = "Optional search keyword; omit to list book/chapter notes") String query,
            @ToolParam(required = false, description = "Optional book ID (locked to active book when reading)") Long bookId,
            @ToolParam(required = false, description = "Optional chapter spine index filter for reflections") Integer spineIndex,
            @ToolParam(required = false, description = "仅筛选划线：YELLOW 核心观点、BLUE 概念定义、GREEN 实践方法、RED 存疑或反驳、PURPLE 佳句摘抄、GRAY 辅助理解") String color,
            @ToolParam(required = false, description = "Max items between 1 and 12") Integer limit,
            ToolContext toolContext) {
        ResolvedScope scope = AgentToolContextKeys.requireScope(toolContext);
        if (scope.hasNoBookNotes()) {
            return "本书暂无个人划线、批注或札记，无需重试。";
        }
        if (scope.chapterOnly()) {
            return "无法核验个人记录是否在本章已读范围内，请仅使用本章已读原文。";
        }
        EvidenceRegistry registry = AgentToolContextKeys.requireRegistry(toolContext);
        Long effectiveBookId = AgentToolContextKeys.enforceBookId(scope, bookId);
        int boundedLimit = limit == null ? 8 : Math.max(1, Math.min(limit, 12));
        String trimmedQuery = query == null ? "" : query.trim();

        return UserContext.callAs(scope.userId(), () -> {
            List<EvidenceItem> rawItems;
            if (trimmedQuery.isEmpty() || effectiveBookId != null || (color != null && !color.isBlank())) {
                rawItems = queryBookScopedNotesAndReflections(
                        scope.userId(), effectiveBookId, trimmedQuery, spineIndex, color, boundedLimit);
            } else {
                ToolResult result = libraryNoteSearchTool.execute(
                        new LibraryNoteSearchTool.Input(trimmedQuery, Math.min(boundedLimit, 10)));
                rawItems = result.evidence();
            }

            if (rawItems.isEmpty()) {
                return "No matching highlights or reflections found.";
            }
            List<EvidenceItem> visibleItems = rawItems.stream()
                    .filter(item -> SpoilerBoundary.allows(scope, item))
                    .toList();
            if (visibleItems.isEmpty()) {
                return scope.spoilerGuard()
                        ? "No highlights or reflections within the current reading boundary."
                        : "No matching highlights or reflections found.";
            }
            List<String> cards = new ArrayList<>(visibleItems.size());
            for (EvidenceItem item : visibleItems) {
                RegisteredEvidence entry = registry.registerItem(item);
                if (entry != null) {
                    cards.add(EvidenceRegistry.toCompactIndexCard(entry));
                }
            }
            return "Notes/reflections found (" + cards.size() + "):\n"
                    + cards.stream().limit(10).collect(Collectors.joining("\n"));
        });
    }

    @Tool(name = "explore_knowledge_graph",
            description = "严禁用于纯时代背景、作者生平、通识概念或剧情问题。仅当读者明确询问跨书主题关联、"
                    + "知识图谱或个人概念脉络时调用。按 concept 探索主题社群与跨书联系，留空查看图谱概览。")
    public String exploreKnowledgeGraph(
            @ToolParam(required = false, description = "Concept name to inspect, or empty for global overview") String concept,
            ToolContext toolContext) {
        ResolvedScope scope = AgentToolContextKeys.requireScope(toolContext);
        EvidenceRegistry registry = AgentToolContextKeys.requireRegistry(toolContext);
        String target = concept == null ? "" : concept.trim();

        return UserContext.callAs(scope.userId(), () -> {
            ToolResult result = conceptGraphTool.execute(new ConceptGraphTool.Input(target));
            List<EvidenceItem> visibleEvidence = result.evidence().stream()
                    .filter(item -> SpoilerBoundary.allows(scope, item))
                    .toList();
            // Free-form graph facts cannot be attributed to a position, so keep them out of a
            // spoiler-guarded book turn; only in-bound evidence cards are surfaced.
            boolean concealFacts = scope.spoilerGuard() && scope.isBookLocked();
            if (!concealFacts) {
                registry.addFacts(result.facts());
            }
            List<String> cards = new ArrayList<>();
            for (EvidenceItem item : visibleEvidence) {
                RegisteredEvidence entry = registry.registerItem(item);
                if (entry != null) {
                    cards.add(EvidenceRegistry.toCompactIndexCard(entry));
                }
            }
            StringBuilder out = new StringBuilder();
            if (concealFacts) {
                out.append("Graph facts are hidden in a spoiler-guarded book scope; only in-bound evidence is shown. ");
            } else {
                out.append("Graph facts (").append(result.facts().size()).append("): ");
                out.append(result.facts().stream().limit(5).collect(Collectors.joining(" | ")));
            }
            if (!cards.isEmpty()) {
                out.append("\nLinked evidence:\n").append(cards.stream().limit(6).collect(Collectors.joining("\n")));
            }
            return out.toString();
        });
    }

    @Tool(name = "get_reading_state",
            description = "Read the reader's bookshelf overview, reading rhythm, active reading plan, "
                    + "and optionally unread shelf books to recommend what to read next.")
    public String getReadingState(
            @ToolParam(required = false, description = "Include active reading plan details (default true)") Boolean includePlan,
            @ToolParam(required = false, description = "Include unread books on shelf for recommendations") Boolean includeUnreadShelf,
            ToolContext toolContext) {
        ResolvedScope scope = AgentToolContextKeys.requireScope(toolContext);
        EvidenceRegistry registry = AgentToolContextKeys.requireRegistry(toolContext);

        return UserContext.callAs(scope.userId(), () -> {
            ToolResult overview = readingOverviewTool.execute(scope.zoneId());
            registry.addFacts(overview.facts());

            List<String> unreadSummary = new ArrayList<>();
            if (Boolean.TRUE.equals(includeUnreadShelf)) {
                jdbc.query("""
                        SELECT id, title, author
                        FROM books
                        WHERE user_id = ? AND reading_status = 'UNREAD'
                        ORDER BY created_at DESC, id DESC
                        LIMIT 10
                        """, rs -> {
                    String title = rs.getString("title");
                    String author = rs.getString("author");
                    String desc = author != null && !author.isBlank()
                            ? "未读书架：《%s》（%s）".formatted(title, author)
                            : "未读书架：《%s》".formatted(title);
                    unreadSummary.add(desc);
                    registry.addFact(desc);
                }, scope.userId());
            }

            String summary = overview.facts().stream().limit(6).collect(Collectors.joining(" "));
            if (!unreadSummary.isEmpty()) {
                summary += " Unread books: " + String.join(", ", unreadSummary);
            }
            return summary;
        });
    }

    public List<EvidenceItem> comparisonNotes(long userId, long bookId, String query) {
        return queryBookScopedNotesAndReflections(userId, bookId, query, null, null, 6);
    }

    private List<EvidenceItem> queryBookScopedNotesAndReflections(
            long userId,
            Long bookId,
            String query,
            Integer spineIndex,
            String color,
            int limit) {
        List<EvidenceItem> results = new ArrayList<>();
        String lowerQuery = query == null || query.isBlank() ? null : "%" + escapeLike(query.toLowerCase(Locale.ROOT)) + "%";
        String upperColor = color == null || color.isBlank() ? null : color.trim().toUpperCase(Locale.ROOT);

        StringBuilder noteSql = new StringBuilder("""
                SELECT n.id, n.book_id, b.title, n.chapter_title, n.color,
                       concat_ws(E'\\n', n.quote, n.content) AS text, n.cfi
                FROM reading_notes n
                JOIN books b ON b.id = n.book_id AND b.user_id = n.user_id
                WHERE n.user_id = ?
                """);
        List<Object> noteArgs = new ArrayList<>();
        noteArgs.add(userId);
        if (bookId != null) {
            noteSql.append(" AND n.book_id = ?");
            noteArgs.add(bookId);
        }
        if (upperColor != null) {
            noteSql.append(" AND upper(n.color) = ?");
            noteArgs.add(upperColor);
        }
        if (lowerQuery != null) {
            noteSql.append(" AND (lower(COALESCE(n.quote, '')) LIKE ? ESCAPE '\\' OR lower(COALESCE(n.content, '')) LIKE ? ESCAPE '\\' OR lower(COALESCE(n.chapter_title, '')) LIKE ? ESCAPE '\\')");
            noteArgs.add(lowerQuery);
            noteArgs.add(lowerQuery);
            noteArgs.add(lowerQuery);
        }
        noteSql.append(" ORDER BY n.created_at ASC, n.id ASC LIMIT ?");
        noteArgs.add(limit);

        results.addAll(jdbc.query(noteSql.toString(), (rs, i) -> new EvidenceItem(
                null, EvidenceType.NOTE, rs.getLong("id"), null, null,
                rs.getLong("book_id"), rs.getString("title"), rs.getString("chapter_title"),
                rs.getString("text"), rs.getString("cfi"), null, NoteColor.valueOf(rs.getString("color"))), noteArgs.toArray()));

        int remaining = Math.max(0, limit - results.size());
        if (remaining > 0 && upperColor == null) {
            StringBuilder refSql = new StringBuilder("""
                    SELECT r.id, r.book_id, b.title, r.chapter_title, r.content, r.spine_index
                    FROM reading_reflections r
                    JOIN books b ON b.id = r.book_id AND b.user_id = r.user_id
                    WHERE r.user_id = ?
                    """);
            List<Object> refArgs = new ArrayList<>();
            refArgs.add(userId);
            if (bookId != null) {
                refSql.append(" AND r.book_id = ?");
                refArgs.add(bookId);
            }
            if (spineIndex != null) {
                refSql.append(" AND r.spine_index = ?");
                refArgs.add(spineIndex);
            }
            if (lowerQuery != null) {
                refSql.append(" AND (lower(r.content) LIKE ? ESCAPE '\\' OR lower(COALESCE(r.chapter_title, '')) LIKE ? ESCAPE '\\')");
                refArgs.add(lowerQuery);
                refArgs.add(lowerQuery);
            }
            refSql.append(" ORDER BY r.created_at DESC, r.id DESC LIMIT ?");
            refArgs.add(remaining);

            results.addAll(jdbc.query(refSql.toString(), (rs, i) -> new EvidenceItem(
                    null, EvidenceType.REFLECTION, null, rs.getLong("id"), null,
                    rs.getLong("book_id"), rs.getString("title"), rs.getString("chapter_title"),
                    rs.getString("content"), null,
                    rs.getObject("spine_index") == null ? null : rs.getInt("spine_index")), refArgs.toArray()));
        }

        return results;
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
