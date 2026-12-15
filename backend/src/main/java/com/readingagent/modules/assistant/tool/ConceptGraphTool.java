package com.readingagent.modules.assistant.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.note.model.NoteColor;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.assistant.model.ToolResult;
import com.readingagent.modules.cache.GraphVersionCache;
import com.readingagent.modules.graph.community.GraphCommunityService;
import com.readingagent.modules.graph.concept.ConceptNormalizer;
import com.readingagent.modules.graph.query.GraphCommunityVO;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * GraphRAG interface to 互文图谱:
 * - Global mode (empty concept): synthesized Louvain theme communities, top recurring concepts,
 *   and top active cross-book relations.
 * - Local 2-hop mode (with concept): direct mentions, active knowledge_links & far-end evidence,
 *   parent community theme summary, and 2-hop bridged concepts/notes.
 */
@Component
public class ConceptGraphTool implements ReadOnlyAgentTool<ConceptGraphTool.Input, ToolResult> {
    static final int MENTION_LIMIT = 6;
    static final int LINK_LIMIT = 6;
    static final int COMMUNITY_LIMIT = 6;
    static final int TWO_HOP_EVIDENCE_LIMIT = 4;

    public record Input(String concept) {
    }

    private final JdbcTemplate jdbc;
    private final Optional<GraphCommunityService> communityService;
    private final GraphVersionCache graphVersionCache;

    public ConceptGraphTool(JdbcTemplate jdbc) {
        this(jdbc, Optional.empty(), Optional.empty());
    }

    public ConceptGraphTool(
            JdbcTemplate jdbc,
            Optional<GraphCommunityService> communityService) {
        this(jdbc, communityService, Optional.empty());
    }

    @Autowired
    public ConceptGraphTool(
            JdbcTemplate jdbc,
            Optional<GraphCommunityService> communityService,
            Optional<GraphVersionCache> graphVersionCache) {
        this.jdbc = jdbc;
        this.communityService = communityService == null ? Optional.empty() : communityService;
        this.graphVersionCache = graphVersionCache == null ? null : graphVersionCache.orElse(null);
    }

    @Override
    public ToolResult execute(Input input) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        String concept = input.concept() == null ? "" : input.concept().strip();
        if (concept.isEmpty()) {
            return graphVersionCache != null
                    ? graphVersionCache.getOrLoad(userId, "concept_graph_tool", "overview", () -> overview(userId))
                    : overview(userId);
        }
        String cacheKey = "concept:" + ConceptNormalizer.key(concept) + "|" + concept.toLowerCase(java.util.Locale.ROOT);
        return graphVersionCache != null
                ? graphVersionCache.getOrLoad(userId, "concept_graph_tool", cacheKey,
                        () -> conceptNeighborhood(userId, concept))
                : conceptNeighborhood(userId, concept);
    }

    private ToolResult overview(long userId) {
        List<String> facts = new ArrayList<>();

        // 1. Global GraphRAG: synthesized cross-book theme communities.
        List<GraphCommunityVO> communities = communityService
                .map(service -> service.listCommunities(userId))
                .orElse(List.of());
        for (GraphCommunityVO community : communities.stream().limit(COMMUNITY_LIMIT).toList()) {
            String concepts = String.join("、", community.concepts().stream().limit(6).toList());
            facts.add("思想主题簇「%s」（%d 本书，%d 个概念：%s）— %s".formatted(
                    community.title(),
                    community.bookCount(),
                    community.conceptCount(),
                    concepts,
                    community.summary()));
        }

        // 2. Top recurring concepts.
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

        // 3. Top active cross-book links.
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
                       COALESCE(concat_ws(E'\\n', n.quote, n.content), r.content) AS text, n.cfi, n.color, r.spine_index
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
                    rs.getObject("spine_index", Integer.class), note ? NoteColor.valueOf(rs.getString("color")) : null);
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
                       concat_ws(E'\\n', sn.quote, sn.content) AS source_text, sn.cfi AS source_cfi, sn.color AS source_color,
                       l.target_note_id, l.target_chunk_id, l.target_book_id, tb.title AS target_book_title,
                       tn.chapter_title AS target_chapter,
                       concat_ws(E'\\n', tn.quote, tn.content) AS target_text, tn.cfi AS target_cfi, tn.color AS target_color,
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
                            rs.getString("source_text"), rs.getString("source_cfi"), null, NoteColor.valueOf(rs.getString("source_color"))));
                }
                String targetType = rs.getString("target_type");
                if ("NOTE".equals(targetType) && rs.getObject("target_note_id") != null && !targetMatched) {
                    putEvidence(evidenceByKey, new EvidenceItem(
                            null, EvidenceType.NOTE, rs.getLong("target_note_id"), null, null,
                            rs.getLong("target_book_id"), targetBook, rs.getString("target_chapter"),
                            rs.getString("target_text"), rs.getString("target_cfi"), null, NoteColor.valueOf(rs.getString("target_color"))));
                } else if ("CHUNK".equals(targetType) && rs.getObject("target_chunk_id") != null) {
                    putEvidence(evidenceByKey, new EvidenceItem(
                            null, EvidenceType.PASSAGE, null, null, rs.getLong("target_chunk_id"),
                            rs.getLong("target_book_id"), targetBook, rs.getString("chunk_chapter"),
                            rs.getString("chunk_text"), null,
                            rs.getObject("chunk_spine") == null ? null : rs.getInt("chunk_spine")));
                }
            }
        }, userId, key, likePattern, userId, likePattern, LINK_LIMIT);

        // Local-to-Global GraphRAG: community theme context & 2-hop sibling concepts/evidence.
        List<String> communityFacts = loadCommunityContextAndTwoHopEvidence(
                userId, key, likePattern, evidenceByKey);

        List<EvidenceItem> items = List.copyOf(evidenceByKey.values());
        List<String> facts = new ArrayList<>();
        if (items.isEmpty() && relationFacts.isEmpty() && communityFacts.isEmpty()) {
            facts.add("互文图谱里没有找到概念「%s」。".formatted(concept));
        } else {
            facts.add("以下是图谱中提到「%s」的笔记、札记及其跨书关联。".formatted(concept));
            facts.addAll(communityFacts);
            facts.addAll(relationFacts);
        }
        return new ToolResult(items, facts);
    }

    private List<String> loadCommunityContextAndTwoHopEvidence(
            long userId, String key, String likePattern, Map<String, EvidenceItem> evidenceByKey) {
        List<String> facts = new ArrayList<>();

        // 1. Parent theme community summary + sibling concepts.
        jdbc.query("""
                WITH matched_concepts AS (
                    SELECT id FROM knowledge_concepts
                    WHERE user_id = ? AND (normalized_name = ? OR name ILIKE ? ESCAPE '\\')
                ),
                matched_comms AS (
                    SELECT DISTINCT kc.id, kc.title, kc.summary
                    FROM matched_concepts mc
                    JOIN knowledge_community_members cm ON cm.concept_id = mc.id AND cm.user_id = ?
                    JOIN knowledge_communities kc ON kc.id = cm.community_id AND kc.user_id = ?
                    LIMIT 2
                )
                SELECT mc.title, mc.summary,
                       string_agg(c.name, '、' ORDER BY cm.centrality DESC, c.id ASC) AS siblings
                FROM matched_comms mc
                JOIN knowledge_community_members cm ON cm.community_id = mc.id AND cm.user_id = ?
                JOIN knowledge_concepts c ON c.id = cm.concept_id AND c.user_id = ?
                GROUP BY mc.id, mc.title, mc.summary
                """, rs -> {
            facts.add("所属思想主题簇「%s」：%s（同簇概念：%s）".formatted(
                    rs.getString("title"),
                    rs.getString("summary"),
                    rs.getString("siblings")));
        }, userId, key, likePattern, userId, userId, userId, userId);

        // 2. 2-hop related concepts (co-occurring in same source OR bridged via active knowledge_links).
        Set<String> twoHopConcepts = new LinkedHashSet<>();
        jdbc.query("""
                WITH matched_concepts AS (
                    SELECT id FROM knowledge_concepts
                    WHERE user_id = ? AND (normalized_name = ? OR name ILIKE ? ESCAPE '\\')
                ),
                co_occurring AS (
                    SELECT m2.concept_id
                    FROM matched_concepts mc
                    JOIN knowledge_mentions m1 ON m1.concept_id = mc.id AND m1.user_id = ?
                    JOIN knowledge_mentions m2 ON m2.source_id = m1.source_id AND m2.user_id = ?
                    WHERE m2.concept_id NOT IN (SELECT id FROM matched_concepts)
                ),
                link_bridged AS (
                    SELECT m2.concept_id
                    FROM matched_concepts mc
                    JOIN knowledge_mentions m1 ON m1.concept_id = mc.id AND m1.user_id = ?
                    JOIN knowledge_sources s1 ON s1.id = m1.source_id AND s1.user_id = ?
                    JOIN knowledge_links l ON l.user_id = ? AND l.removed_at IS NULL AND l.target_type = 'NOTE'
                         AND (l.source_note_id = s1.note_id OR l.target_note_id = s1.note_id)
                    JOIN knowledge_sources s2 ON s2.user_id = ?
                         AND s2.note_id = CASE WHEN l.source_note_id = s1.note_id THEN l.target_note_id ELSE l.source_note_id END
                    JOIN knowledge_mentions m2 ON m2.source_id = s2.id AND m2.user_id = ?
                    WHERE m2.concept_id NOT IN (SELECT id FROM matched_concepts)
                ),
                two_hop AS (
                    SELECT concept_id FROM co_occurring
                    UNION
                    SELECT concept_id FROM link_bridged
                )
                SELECT c.name
                FROM two_hop th
                JOIN knowledge_concepts c ON c.id = th.concept_id AND c.user_id = ?
                ORDER BY c.id ASC
                LIMIT 8
                """, rs -> {
            twoHopConcepts.add(rs.getString("name"));
        }, userId, key, likePattern, userId, userId, userId, userId, userId, userId, userId, userId);

        if (!twoHopConcepts.isEmpty()) {
            facts.add("二跳关联概念：%s。".formatted(String.join("、", twoHopConcepts)));
        }

        // 3. Pull up to TWO_HOP_EVIDENCE_LIMIT additional cross-book notes from sibling concepts in same community.
        jdbc.query("""
                WITH matched_concepts AS (
                    SELECT id FROM knowledge_concepts
                    WHERE user_id = ? AND (normalized_name = ? OR name ILIKE ? ESCAPE '\\')
                ),
                sibling_concepts AS (
                    SELECT DISTINCT cm2.concept_id
                    FROM matched_concepts mc
                    JOIN knowledge_community_members cm1 ON cm1.concept_id = mc.id AND cm1.user_id = ?
                    JOIN knowledge_community_members cm2 ON cm2.community_id = cm1.community_id AND cm2.user_id = ?
                    WHERE cm2.concept_id NOT IN (SELECT id FROM matched_concepts)
                )
                SELECT DISTINCT s.source_type, s.book_id, b.title, n.id AS note_id, r.id AS reflection_id,
                       COALESCE(n.chapter_title, r.chapter_title) AS chapter_title,
                       COALESCE(concat_ws(E'\\n', n.quote, n.content), r.content) AS text, n.cfi, n.color, r.spine_index,
                       s.id AS source_id
                FROM sibling_concepts sc
                JOIN knowledge_mentions m ON m.concept_id = sc.concept_id AND m.user_id = ?
                JOIN knowledge_sources s ON s.id = m.source_id AND s.user_id = ?
                JOIN books b ON b.id = s.book_id AND b.user_id = s.user_id
                LEFT JOIN reading_notes n ON n.id = s.note_id AND n.user_id = s.user_id
                LEFT JOIN reading_reflections r ON r.id = s.reflection_id AND r.user_id = s.user_id
                WHERE COALESCE(n.id, r.id) IS NOT NULL
                ORDER BY s.id DESC
                LIMIT ?
                """, rs -> {
            boolean note = "NOTE".equals(rs.getString("source_type"));
            putEvidence(evidenceByKey, new EvidenceItem(
                    null, note ? EvidenceType.NOTE : EvidenceType.REFLECTION,
                    note ? rs.getLong("note_id") : null, note ? null : rs.getLong("reflection_id"), null,
                    rs.getLong("book_id"), rs.getString("title"), rs.getString("chapter_title"),
                    rs.getString("text"), rs.getString("cfi"),
                    rs.getObject("spine_index", Integer.class), note ? NoteColor.valueOf(rs.getString("color")) : null));
        }, userId, key, likePattern, userId, userId, userId, userId, TWO_HOP_EVIDENCE_LIMIT);

        return facts;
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
