package com.readingagent.modules.assistant.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.assistant.model.ToolResult;
import com.readingagent.modules.graph.concept.ConceptNormalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The 互文图谱 as text: with a concept, the notes and reflections that mention it across books
 * plus active knowledge_links relations (COMPLEMENT/CONTRAST/EXTENDS) and far-end evidence;
 * without one, the reader's most widespread concepts and top active cross-book relations.
 */
@Component
public class ConceptGraphTool implements ReadOnlyAgentTool<ConceptGraphTool.Input, ToolResult> {
    static final int MENTION_LIMIT = 6;
    static final int LINK_LIMIT = 6;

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
            return overview(userId);
        }
        return conceptNeighborhood(userId, concept);
    }

    private ToolResult overview(long userId) {
        List<String> facts = new ArrayList<>();
        jdbc.query("""
                SELECT c.name, COUNT(DISTINCT s.book_id) AS books, COUNT(*) AS mentions,
                       string_agg(DISTINCT b.title, '、') AS titles
                FROM knowledge_concepts c
                JOIN knowledge_mentions m ON m.concept_id = c.id AND m.user_id = c.user_id
                JOIN knowledge_sources s ON s.id = m.source_id AND s.user_id = c.user_id
                JOIN books b ON b.id = s.book_id AND b.user_id = s.user_id
                WHERE c.user_id = ?
                GROUP BY c.id, c.name
                ORDER BY books DESC, mentions DESC, c.id
                LIMIT 12
                """, rs -> {
            facts.add("图谱概念「%s」：%d 本书中出现 %d 次（%s）。".formatted(
                    rs.getString("name"),
                    rs.getInt("books"),
                    rs.getInt("mentions"),
                    rs.getString("titles")));
        }, userId);

        jdbc.query("""
                SELECT l.relation_type, l.explanation, sb.title AS source_book, tb.title AS target_book
                FROM knowledge_links l
                JOIN books sb ON sb.id = l.source_book_id AND sb.user_id = l.user_id
                JOIN books tb ON tb.id = l.target_book_id AND tb.user_id = l.user_id
                WHERE l.user_id = ? AND l.removed_at IS NULL
                ORDER BY (l.source_book_id <> l.target_book_id) DESC, COALESCE(l.confidence, 0.5) DESC, l.id DESC
                LIMIT ?
                """, rs -> {
            facts.add("图谱关联（%s）：《%s》→《%s》— %s".formatted(
                    relationLabel(rs.getString("relation_type")),
                    rs.getString("source_book"),
                    rs.getString("target_book"),
                    rs.getString("explanation")));
        }, userId, LINK_LIMIT);

        if (facts.isEmpty()) {
            facts.add("互文图谱里还没有概念。");
        }
        return new ToolResult(List.of(), facts);
    }

    private ToolResult conceptNeighborhood(long userId, String concept) {
        String key = ConceptNormalizer.key(concept);
        String likePattern = "%" + escapeLike(concept) + "%";
        Map<String, EvidenceItem> evidenceByKey = new LinkedHashMap<>();

        List<EvidenceItem> directMentions = jdbc.query("""
                SELECT s.source_type, s.book_id, b.title, n.id AS note_id, r.id AS reflection_id,
                       COALESCE(n.chapter_title, r.chapter_title) AS chapter_title,
                       COALESCE(concat_ws(E'\\n', n.quote, n.content), r.content) AS text, n.cfi, r.spine_index
                FROM knowledge_concepts c
                JOIN knowledge_mentions m ON m.concept_id = c.id AND m.user_id = c.user_id
                JOIN knowledge_sources s ON s.id = m.source_id AND s.user_id = c.user_id
                JOIN books b ON b.id = s.book_id AND b.user_id = s.user_id
                LEFT JOIN reading_notes n ON n.id = s.note_id AND n.user_id = s.user_id
                LEFT JOIN reading_reflections r ON r.id = s.reflection_id AND r.user_id = s.user_id
                WHERE c.user_id = ? AND (c.normalized_name = ? OR c.name ILIKE ? ESCAPE '\\')
                ORDER BY s.id DESC
                LIMIT ?
                """, (rs, i) -> {
            boolean note = "NOTE".equals(rs.getString("source_type"));
            return new EvidenceItem(null, note ? EvidenceType.NOTE : EvidenceType.REFLECTION,
                    note ? rs.getLong("note_id") : null, note ? null : rs.getLong("reflection_id"), null,
                    rs.getLong("book_id"), rs.getString("title"), rs.getString("chapter_title"),
                    rs.getString("text"), rs.getString("cfi"),
                    rs.getObject("spine_index") == null ? null : rs.getInt("spine_index"));
        }, userId, key, likePattern, MENTION_LIMIT);

        for (EvidenceItem item : directMentions) {
            putEvidence(evidenceByKey, item);
        }

        List<String> relationFacts = new ArrayList<>();
        jdbc.query("""
                WITH matched_notes AS (
                    SELECT DISTINCT s.note_id
                    FROM knowledge_concepts c
                    JOIN knowledge_mentions m ON m.concept_id = c.id AND m.user_id = c.user_id
                    JOIN knowledge_sources s ON s.id = m.source_id AND s.user_id = c.user_id
                    WHERE c.user_id = ? AND s.note_id IS NOT NULL
                      AND (c.normalized_name = ? OR c.name ILIKE ? ESCAPE '\\')
                )
                SELECT l.relation_type, l.explanation, l.target_type,
                       l.source_note_id, l.source_book_id, sb.title AS source_book_title,
                       sn.chapter_title AS source_chapter,
                       concat_ws(E'\\n', sn.quote, sn.content) AS source_text, sn.cfi AS source_cfi,
                       l.target_note_id, l.target_chunk_id, l.target_book_id, tb.title AS target_book_title,
                       tn.chapter_title AS target_chapter,
                       concat_ws(E'\\n', tn.quote, tn.content) AS target_text, tn.cfi AS target_cfi,
                       tc.chapter_title AS chunk_chapter, tc.content AS chunk_text,
                       CASE WHEN (tc.anchor_json ->> 'spineIndex') ~ '^[0-9]+$'
                            THEN (tc.anchor_json ->> 'spineIndex')::INTEGER END AS chunk_spine,
                       (l.source_note_id IN (SELECT note_id FROM matched_notes)) AS source_matched,
                       (l.target_note_id IN (SELECT note_id FROM matched_notes)) AS target_matched
                FROM knowledge_links l
                JOIN books sb ON sb.id = l.source_book_id AND sb.user_id = l.user_id
                JOIN books tb ON tb.id = l.target_book_id AND tb.user_id = l.user_id
                JOIN reading_notes sn ON sn.id = l.source_note_id AND sn.user_id = l.user_id
                LEFT JOIN reading_notes tn ON tn.id = l.target_note_id AND tn.user_id = l.user_id
                LEFT JOIN book_chunks tc ON tc.id = l.target_chunk_id AND tc.user_id = l.user_id
                WHERE l.user_id = ? AND l.removed_at IS NULL
                  AND (
                      l.source_note_id IN (SELECT note_id FROM matched_notes)
                      OR l.target_note_id IN (SELECT note_id FROM matched_notes)
                      OR l.explanation ILIKE ? ESCAPE '\\'
                  )
                ORDER BY (l.source_book_id <> l.target_book_id) DESC, COALESCE(l.confidence, 0.5) DESC, l.id DESC
                LIMIT ?
                """, rs -> {
            String relation = relationLabel(rs.getString("relation_type"));
            String sourceBook = rs.getString("source_book_title");
            String targetBook = rs.getString("target_book_title");
            String explanation = rs.getString("explanation");
            relationFacts.add("图谱关联（%s）：《%s》→《%s》— %s".formatted(
                    relation, sourceBook, targetBook, explanation));

            boolean sourceMatched = rs.getBoolean("source_matched");
            boolean targetMatched = rs.getBoolean("target_matched");
            if (!sourceMatched || !targetMatched) {
                if (!sourceMatched) {
                    putEvidence(evidenceByKey, new EvidenceItem(
                            null, EvidenceType.NOTE, rs.getLong("source_note_id"), null, null,
                            rs.getLong("source_book_id"), sourceBook, rs.getString("source_chapter"),
                            rs.getString("source_text"), rs.getString("source_cfi"), null));
                }
                String targetType = rs.getString("target_type");
                if ("NOTE".equals(targetType) && rs.getObject("target_note_id") != null && !targetMatched) {
                    putEvidence(evidenceByKey, new EvidenceItem(
                            null, EvidenceType.NOTE, rs.getLong("target_note_id"), null, null,
                            rs.getLong("target_book_id"), targetBook, rs.getString("target_chapter"),
                            rs.getString("target_text"), rs.getString("target_cfi"), null));
                } else if ("CHUNK".equals(targetType) && rs.getObject("target_chunk_id") != null) {
                    putEvidence(evidenceByKey, new EvidenceItem(
                            null, EvidenceType.PASSAGE, null, null, rs.getLong("target_chunk_id"),
                            rs.getLong("target_book_id"), targetBook, rs.getString("chunk_chapter"),
                            rs.getString("chunk_text"), null,
                            rs.getObject("chunk_spine") == null ? null : rs.getInt("chunk_spine")));
                }
            }
        }, userId, key, likePattern, userId, likePattern, LINK_LIMIT);

        List<EvidenceItem> items = List.copyOf(evidenceByKey.values());
        List<String> facts = new ArrayList<>();
        if (items.isEmpty() && relationFacts.isEmpty()) {
            facts.add("互文图谱里没有找到概念「%s」。".formatted(concept));
        } else {
            facts.add("以下是图谱中提到「%s」的笔记、札记及其跨书关联。".formatted(concept));
            facts.addAll(relationFacts);
        }
        return new ToolResult(items, facts);
    }

    private static void putEvidence(Map<String, EvidenceItem> target, EvidenceItem item) {
        if (item.text() == null || item.text().isBlank()) {
            return;
        }
        String key = switch (item.type()) {
            case NOTE -> "NOTE:" + item.noteId();
            case REFLECTION -> "REFLECTION:" + item.reflectionId();
            case PASSAGE -> "PASSAGE:" + item.chunkId();
        };
        target.putIfAbsent(key, item);
    }

    private static String relationLabel(String relationType) {
        if (relationType == null) {
            return "关联";
        }
        return switch (relationType) {
            case "COMPLEMENT" -> "互补";
            case "CONTRAST" -> "对照/张力";
            case "EXTENDS" -> "延伸";
            default -> relationType;
        };
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
