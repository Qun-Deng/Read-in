package com.readingagent.modules.assistant.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.assistant.model.ToolResult;
import com.readingagent.modules.graph.concept.ConceptNormalizer;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The 互文图谱 as text: with a concept, the notes and reflections that mention it across books;
 * without one, the reader's most widespread concepts.
 */
@Component
public class ConceptGraphTool implements ReadOnlyAgentTool<ConceptGraphTool.Input, ToolResult> {
    static final int MENTION_LIMIT = 6;

    public record Input(String concept) {
    }

    private final JdbcTemplate jdbc;

    public ConceptGraphTool(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public ToolResult execute(Input input) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        String concept = input.concept() == null ? "" : input.concept().strip();
        if (concept.isEmpty()) {
            List<String> facts = new ArrayList<>();
            jdbc.query("""
                    SELECT c.name, COUNT(DISTINCT s.book_id) AS books, COUNT(*) AS mentions,
                           string_agg(DISTINCT b.title, '、') AS titles
                    FROM knowledge_concepts c
                    JOIN knowledge_mentions m ON m.concept_id = c.id
                    JOIN knowledge_sources s ON s.id = m.source_id
                    JOIN books b ON b.id = s.book_id
                    WHERE c.user_id = ?
                    GROUP BY c.id, c.name
                    ORDER BY books DESC, mentions DESC, c.id
                    LIMIT 12
                    """, rs -> {
                facts.add("图谱概念「%s」：%d 本书中出现 %d 次（%s）。".formatted(rs.getString("name"),
                        rs.getInt("books"), rs.getInt("mentions"), rs.getString("titles")));
            }, userId);
            if (facts.isEmpty()) {
                facts.add("互文图谱里还没有概念。");
            }
            return new ToolResult(List.of(), facts);
        }
        String key = ConceptNormalizer.key(concept);
        List<EvidenceItem> items = jdbc.query("""
                SELECT s.source_type, s.book_id, b.title, n.id AS note_id, r.id AS reflection_id,
                       COALESCE(n.chapter_title, r.chapter_title) AS chapter_title,
                       COALESCE(concat_ws(E'\\n', n.quote, n.content), r.content) AS text, n.cfi, r.spine_index
                FROM knowledge_concepts c
                JOIN knowledge_mentions m ON m.concept_id = c.id
                JOIN knowledge_sources s ON s.id = m.source_id
                JOIN books b ON b.id = s.book_id
                LEFT JOIN reading_notes n ON n.id = s.note_id
                LEFT JOIN reading_reflections r ON r.id = s.reflection_id
                WHERE c.user_id = ? AND (c.normalized_name = ? OR c.name ILIKE ?)
                ORDER BY s.id DESC
                LIMIT ?
                """, (rs, i) -> {
            boolean note = "NOTE".equals(rs.getString("source_type"));
            return new EvidenceItem(null, note ? EvidenceType.NOTE : EvidenceType.REFLECTION,
                    note ? rs.getLong("note_id") : null, note ? null : rs.getLong("reflection_id"), null,
                    rs.getLong("book_id"), rs.getString("title"), rs.getString("chapter_title"),
                    rs.getString("text"), rs.getString("cfi"),
                    rs.getObject("spine_index") == null ? null : rs.getInt("spine_index"));
        }, userId, key, "%" + concept.replace("%", "\\%").replace("_", "\\_") + "%", MENTION_LIMIT);
        List<String> facts = items.isEmpty()
                ? List.of("互文图谱里没有找到概念「%s」。".formatted(concept))
                : List.of("以下是图谱中提到「%s」的笔记与札记。".formatted(concept));
        return new ToolResult(items, facts);
    }
}
