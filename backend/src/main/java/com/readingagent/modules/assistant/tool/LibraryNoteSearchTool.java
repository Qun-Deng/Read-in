package com.readingagent.modules.assistant.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.assistant.model.ToolResult;
import java.util.Comparator;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** The reader's own highlights, annotations and reflections across every book, ranked by text overlap. */
@Component
public class LibraryNoteSearchTool implements ReadOnlyAgentTool<LibraryNoteSearchTool.Input, ToolResult> {
    static final int CANDIDATES = 400;
    static final double MIN_SCORE = 0.2;

    public record Input(String query, int limit) {
    }

    private record Scored(EvidenceItem item, double score) {
    }

    private final JdbcTemplate jdbc;

    public LibraryNoteSearchTool(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public ToolResult execute(Input input) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        if (input.query() == null || input.query().isBlank()) {
            return ToolResult.empty();
        }
        List<EvidenceItem> candidates = jdbc.query("""
                (SELECT 'NOTE' AS type, n.id, n.book_id, b.title, n.chapter_title,
                        concat_ws(E'\\n', n.quote, n.content) AS text, n.cfi, NULL::INTEGER AS spine_index,
                        n.created_at
                 FROM reading_notes n JOIN books b ON b.id = n.book_id AND b.user_id = n.user_id
                 WHERE n.user_id = ? ORDER BY n.created_at DESC LIMIT ?)
                UNION ALL
                (SELECT 'REFLECTION', r.id, r.book_id, b.title, r.chapter_title, r.content, NULL, r.spine_index,
                        r.created_at
                 FROM reading_reflections r JOIN books b ON b.id = r.book_id AND b.user_id = r.user_id
                 WHERE r.user_id = ? ORDER BY r.created_at DESC LIMIT ?)
                """, (rs, i) -> {
            boolean note = "NOTE".equals(rs.getString("type"));
            long id = rs.getLong("id");
            return new EvidenceItem(null, note ? EvidenceType.NOTE : EvidenceType.REFLECTION,
                    note ? id : null, note ? null : id, null, rs.getLong("book_id"), rs.getString("title"),
                    rs.getString("chapter_title"), rs.getString("text"), rs.getString("cfi"),
                    rs.getObject("spine_index") == null ? null : rs.getInt("spine_index"));
        }, userId, CANDIDATES, userId, CANDIDATES / 2);
        String query = input.query();
        List<EvidenceItem> ranked = candidates.stream()
                .map(item -> new Scored(item, Math.max(
                        TextSimilarity.score(query, item.text()),
                        TextSimilarity.score(query, item.bookTitle() + " " + nullToEmpty(item.chapterTitle())) * 0.6)))
                .filter(scored -> scored.score() >= MIN_SCORE)
                .sorted(Comparator.comparingDouble(Scored::score).reversed())
                .limit(Math.max(1, Math.min(input.limit(), 10)))
                .map(Scored::item)
                .toList();
        return new ToolResult(ranked, List.of());
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
