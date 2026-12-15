package com.readingagent.modules.graph.query;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.cache.GraphVersionCache;
import com.readingagent.modules.graph.community.GraphCommunityService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads the 互文图谱. Without a book: books and their shared concepts plus book-to-book relation
 * counts. With a book: its notes and reflections, their concepts, and every relation touching the
 * book, including the far ends in other books.
 */
@Service
public class GraphQueryService {
    public static final int DEFAULT_CONCEPTS = 40;
    public static final int MAX_CONCEPTS = 120;
    static final int MAX_ITEMS = 300;
    private static final int LABEL_LENGTH = 80;

    private final NamedParameterJdbcTemplate jdbc;
    private final Optional<GraphCommunityService> communityService;
    private final GraphVersionCache graphVersionCache;

    public GraphQueryService(NamedParameterJdbcTemplate jdbc) {
        this(jdbc, Optional.empty(), Optional.empty());
    }

    public GraphQueryService(
            NamedParameterJdbcTemplate jdbc,
            Optional<GraphCommunityService> communityService) {
        this(jdbc, communityService, Optional.empty());
    }

    @Autowired
    public GraphQueryService(
            NamedParameterJdbcTemplate jdbc,
            Optional<GraphCommunityService> communityService,
            Optional<GraphVersionCache> graphVersionCache) {
        this.jdbc = jdbc;
        this.communityService = communityService == null ? Optional.empty() : communityService;
        this.graphVersionCache = graphVersionCache == null ? null : graphVersionCache.orElse(null);
    }

    @Transactional(readOnly = true)
    public GraphVO graph(Long bookId, Integer conceptLimit) {
        long userId = currentUser();
        int limit = conceptLimit == null ? DEFAULT_CONCEPTS : conceptLimit;
        if (limit < 1 || limit > MAX_CONCEPTS) {
            throw new BusinessException("Concept limit must be between 1 and " + MAX_CONCEPTS);
        }
        var params = new MapSqlParameterSource("userId", userId).addValue("limit", limit).addValue("bookId", bookId);
        if (bookId != null) {
            Integer owned = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM books WHERE id = :bookId AND user_id = :userId", params, Integer.class);
            if (owned == null || owned == 0) {
                throw new BusinessException(404, "书籍不存在");
            }
        }
        long pending = jdbc.queryForObject("""
                SELECT COUNT(*) FROM knowledge_sources
                WHERE user_id = :userId AND indexed_at IS NULL AND (CAST(:bookId AS BIGINT) IS NULL OR book_id = :bookId)
                """, params, Long.class);
        return bookId == null ? overview(params, limit, pending) : bookGraph(params, limit, pending);
    }

    @Transactional
    public void removeLink(Long linkId) {
        long userId = currentUser();
        var params = new MapSqlParameterSource("userId", userId).addValue("id", linkId);
        int updated = jdbc.update("""
                UPDATE knowledge_links SET removed_at = now(), updated_at = now()
                WHERE id = :id AND user_id = :userId AND removed_at IS NULL
                """, params);
        if (updated == 0) {
            throw new BusinessException(404, "Link not found");
        }
        if (graphVersionCache != null) {
            graphVersionCache.bump(userId);
        }
    }

    @Transactional(readOnly = true)
    public List<RelatedLinkVO> linksOfNote(Long noteId) {
        var params = new MapSqlParameterSource("userId", currentUser()).addValue("noteId", noteId);
        Integer owned = jdbc.queryForObject(
                "SELECT COUNT(*) FROM reading_notes WHERE id = :noteId AND user_id = :userId", params, Integer.class);
        if (owned == null || owned == 0) {
            throw new BusinessException(404, "Note not found");
        }
        List<RelatedLinkVO> links = new ArrayList<>();
        for (LinkRow link : activeLinks(params, "(l.source_note_id = :noteId OR l.target_note_id = :noteId)")) {
            boolean outgoing = link.sourceNote().refId().equals(noteId);
            links.add(new RelatedLinkVO(link.id(), link.relationType(), link.explanation(),
                    outgoing ? link.target() : link.sourceNote()));
        }
        return links;
    }

    private GraphVO overview(MapSqlParameterSource params, int limit, long pending) {
        long userId = (Long) params.getValue("userId");
        Map<Long, Long> conceptCommunity = communityService
                .map(service -> service.conceptToCommunityMap(userId))
                .orElse(Map.of());
        Map<String, GraphNode> nodes = new LinkedHashMap<>();
        List<GraphEdge> edges = new ArrayList<>();
        List<Long> conceptIds = new ArrayList<>();
        jdbc.query("""
                SELECT c.id, c.name, COUNT(*) AS mentions
                FROM knowledge_concepts c
                JOIN knowledge_mentions m ON m.concept_id = c.id
                JOIN knowledge_sources s ON s.id = m.source_id
                WHERE c.user_id = :userId
                GROUP BY c.id, c.name
                ORDER BY COUNT(DISTINCT s.book_id) DESC, COUNT(*) DESC, c.id
                LIMIT :limit + 1
                """, params, rs -> {
            long id = rs.getLong("id");
            conceptIds.add(id);
            nodes.put("concept:" + id, concept(rs, conceptCommunity.get(id)));
        });
        boolean truncated = trimConcepts(conceptIds, nodes, params.getValues().get("limit"));

        Map<Long, Integer> bookWeight = new LinkedHashMap<>();
        if (!conceptIds.isEmpty()) {
            jdbc.query("""
                    SELECT s.book_id, m.concept_id, COUNT(*) AS weight
                    FROM knowledge_mentions m JOIN knowledge_sources s ON s.id = m.source_id
                    WHERE m.user_id = :userId AND m.concept_id IN (:conceptIds)
                    GROUP BY s.book_id, m.concept_id
                    """, new MapSqlParameterSource(params.getValues()).addValue("conceptIds", conceptIds), rs -> {
                long book = rs.getLong("book_id");
                int weight = rs.getInt("weight");
                edges.add(new GraphEdge("mentions:book:" + book + ":" + rs.getLong("concept_id"),
                        "book:" + book, "concept:" + rs.getLong("concept_id"), "MENTIONS", null, null, null, weight));
                bookWeight.merge(book, weight, Integer::sum);
            });
        }
        jdbc.query("""
                SELECT LEAST(source_book_id, target_book_id) AS a, GREATEST(source_book_id, target_book_id) AS b,
                       COUNT(*) AS weight
                FROM knowledge_links
                WHERE user_id = :userId AND removed_at IS NULL AND source_book_id <> target_book_id
                GROUP BY 1, 2
                """, params, rs -> {
            long a = rs.getLong("a");
            long b = rs.getLong("b");
            int weight = rs.getInt("weight");
            edges.add(new GraphEdge("relates:book:" + a + ":" + b, "book:" + a, "book:" + b,
                    "RELATES", null, null, null, weight));
            bookWeight.merge(a, weight, Integer::sum);
            bookWeight.merge(b, weight, Integer::sum);
        });
        if (!bookWeight.isEmpty()) {
            jdbc.query("SELECT id, title FROM books WHERE user_id = :userId AND id IN (:ids) ORDER BY id",
                    new MapSqlParameterSource(params.getValues()).addValue("ids", bookWeight.keySet()), rs -> {
                long id = rs.getLong("id");
                nodes.put("book:" + id, new GraphNode("book:" + id, GraphNodeType.BOOK, id, rs.getString("title"),
                        id, rs.getString("title"), null, null, null, bookWeight.get(id)));
            });
        }
        List<GraphCommunityVO> communities = communityService
                .map(service -> service.listCommunities(userId))
                .orElse(List.of());
        return new GraphVO(List.copyOf(nodes.values()), edges, truncated, pending, communities);
    }

    private GraphVO bookGraph(MapSqlParameterSource params, int limit, long pending) {
        long userId = (Long) params.getValue("userId");
        Map<Long, Long> conceptCommunity = communityService
                .map(service -> service.conceptToCommunityMap(userId))
                .orElse(Map.of());
        Map<String, GraphNode> nodes = new LinkedHashMap<>();
        List<GraphEdge> edges = new ArrayList<>();
        List<Long> conceptIds = new ArrayList<>();
        jdbc.query("""
                SELECT c.id, c.name, COUNT(*) AS mentions
                FROM knowledge_concepts c
                JOIN knowledge_mentions m ON m.concept_id = c.id
                JOIN knowledge_sources s ON s.id = m.source_id
                WHERE c.user_id = :userId AND s.book_id = :bookId
                GROUP BY c.id, c.name
                ORDER BY COUNT(*) DESC, c.id
                LIMIT :limit + 1
                """, params, rs -> {
            long id = rs.getLong("id");
            conceptIds.add(id);
            nodes.put("concept:" + id, concept(rs, conceptCommunity.get(id)));
        });
        boolean truncated = trimConcepts(conceptIds, nodes, params.getValues().get("limit"));

        if (!conceptIds.isEmpty()) {
            var withConcepts = new MapSqlParameterSource(params.getValues())
                    .addValue("conceptIds", conceptIds).addValue("maxItems", MAX_ITEMS + 1);
            List<Object[]> mentions = new ArrayList<>();
            jdbc.query("""
                    SELECT s.source_type, s.book_id, b.title AS book_title, m.concept_id,
                           n.id AS note_id, n.quote, n.content AS note_content, n.chapter_title AS note_chapter, n.cfi,
                           r.id AS reflection_id, r.content AS reflection_content,
                           r.chapter_title AS reflection_chapter, r.spine_index
                    FROM knowledge_mentions m
                    JOIN knowledge_sources s ON s.id = m.source_id
                    JOIN books b ON b.id = s.book_id
                    LEFT JOIN reading_notes n ON n.id = s.note_id
                    LEFT JOIN reading_reflections r ON r.id = s.reflection_id
                    WHERE m.user_id = :userId AND s.book_id = :bookId AND m.concept_id IN (:conceptIds)
                    ORDER BY s.id
                    """, withConcepts, rs -> {
                GraphNode item = "NOTE".equals(rs.getString("source_type"))
                        ? noteNode(rs.getLong("note_id"), rs.getLong("book_id"), rs.getString("book_title"),
                                rs.getString("note_chapter"), rs.getString("cfi"),
                                rs.getString("quote"), rs.getString("note_content"))
                        : reflectionNode(rs);
                mentions.add(new Object[] {item, rs.getLong("concept_id")});
            });
            for (Object[] mention : mentions) {
                GraphNode item = (GraphNode) mention[0];
                if (!nodes.containsKey(item.id())) {
                    if (itemCount(nodes) >= MAX_ITEMS) {
                        truncated = true;
                        continue;
                    }
                    nodes.put(item.id(), item);
                }
                String concept = "concept:" + mention[1];
                edges.add(new GraphEdge("mentions:" + item.id() + ":" + mention[1], item.id(), concept,
                        "MENTIONS", null, null, null, 1));
            }
        }
        for (LinkRow link : activeLinks(params, "(l.source_book_id = :bookId OR l.target_book_id = :bookId)")) {
            if (itemCount(nodes) >= MAX_ITEMS
                    && !(nodes.containsKey(link.sourceNote().id()) && nodes.containsKey(link.target().id()))) {
                truncated = true;
                continue;
            }
            nodes.putIfAbsent(link.sourceNote().id(), link.sourceNote());
            nodes.putIfAbsent(link.target().id(), link.target());
            edges.add(new GraphEdge("link:" + link.id(), link.sourceNote().id(), link.target().id(), "RELATES",
                    link.relationType(), link.explanation(), link.id(), 1));
        }
        Set<Long> visibleCommunityIds = conceptIds.stream()
                .map(conceptCommunity::get)
                .filter(id -> id != null)
                .collect(Collectors.toSet());
        List<GraphCommunityVO> communities = visibleCommunityIds.isEmpty()
                ? List.of()
                : communityService
                        .map(service -> service.listCommunities(userId).stream()
                                .filter(c -> visibleCommunityIds.contains(c.id()))
                                .toList())
                        .orElse(List.of());
        return new GraphVO(List.copyOf(nodes.values()), edges, truncated, pending, communities);
    }

    public record LinkRow(Long id, String relationType, String explanation, GraphNode sourceNote, GraphNode target) {
    }

    @Transactional(readOnly = true)
    public List<LinkRow> between(long first, long second) {
        var params = new MapSqlParameterSource("userId", currentUser()).addValue("a", first).addValue("b", second);
        return activeLinks(params, """
                ((l.source_book_id=:a AND l.target_book_id=:b)
                 OR (l.source_book_id=:b AND l.target_book_id=:a))
                """);
    }

    private List<LinkRow> activeLinks(MapSqlParameterSource params, String where) {
        return jdbc.query("""
                SELECT l.id, l.relation_type, l.explanation, l.target_type,
                       sn.id AS s_id, sn.book_id AS s_book, sb.title AS s_title, sn.chapter_title AS s_chapter,
                       sn.cfi AS s_cfi, sn.quote AS s_quote, sn.content AS s_content,
                       tn.id AS tn_id, tn.chapter_title AS tn_chapter, tn.cfi AS tn_cfi,
                       tn.quote AS tn_quote, tn.content AS tn_content,
                       c.id AS c_id, c.content AS c_content, COALESCE(c.anchor_json ->> 'chapterTitle', c.chapter_title) AS c_chapter,
                       CAST(c.anchor_json ->> 'spineIndex' AS INTEGER) AS c_spine,
                       c.anchor_json ->> 'excerpt' AS c_excerpt,
                       l.target_book_id AS t_book, tb.title AS t_title
                FROM knowledge_links l
                JOIN reading_notes sn ON sn.id = l.source_note_id AND sn.user_id=l.user_id AND sn.book_id=l.source_book_id
                JOIN books sb ON sb.id = l.source_book_id AND sb.user_id=l.user_id
                JOIN books tb ON tb.id = l.target_book_id AND tb.user_id=l.user_id
                LEFT JOIN reading_notes tn ON tn.id = l.target_note_id AND tn.user_id=l.user_id AND tn.book_id=tb.id
                LEFT JOIN book_chunks c ON c.id = l.target_chunk_id AND c.user_id=l.user_id AND c.book_id=tb.id
                WHERE l.user_id = :userId AND l.removed_at IS NULL AND (tn.id IS NOT NULL OR c.id IS NOT NULL) AND
                """ + where + " ORDER BY l.confidence DESC NULLS LAST, l.id LIMIT " + MAX_ITEMS,
                params, (rs, row) -> {
                    GraphNode source = noteNode(rs.getLong("s_id"), rs.getLong("s_book"), rs.getString("s_title"),
                            rs.getString("s_chapter"), rs.getString("s_cfi"), rs.getString("s_quote"),
                            rs.getString("s_content"));
                    GraphNode target = "NOTE".equals(rs.getString("target_type"))
                            ? noteNode(rs.getLong("tn_id"), rs.getLong("t_book"), rs.getString("t_title"),
                                    rs.getString("tn_chapter"), rs.getString("tn_cfi"), rs.getString("tn_quote"),
                                    rs.getString("tn_content"))
                            : passageNode(rs);
                    return new LinkRow(rs.getLong("id"), rs.getString("relation_type"),
                            rs.getString("explanation"), source, target);
                });
    }

    private static boolean trimConcepts(List<Long> ids, Map<String, GraphNode> nodes, Object limitValue) {
        int limit = (Integer) limitValue;
        if (ids.size() <= limit) {
            return false;
        }
        Long dropped = ids.removeLast();
        nodes.remove("concept:" + dropped);
        return true;
    }

    private static long itemCount(Map<String, GraphNode> nodes) {
        return nodes.values().stream().filter(node -> node.type() != GraphNodeType.CONCEPT).count();
    }

    private static GraphNode concept(ResultSet rs, Long communityId) throws SQLException {
        long id = rs.getLong("id");
        return new GraphNode("concept:" + id, GraphNodeType.CONCEPT, id, rs.getString("name"),
                null, null, null, null, null, rs.getInt("mentions"), communityId);
    }

    private static GraphNode noteNode(long id, long bookId, String bookTitle, String chapter, String cfi,
                                      String quote, String content) {
        String label = quote != null && !quote.isBlank() ? quote : content;
        return new GraphNode("note:" + id, GraphNodeType.NOTE, id, shorten(label), bookId, bookTitle,
                chapter, cfi, null, 1);
    }

    private static GraphNode reflectionNode(ResultSet rs) throws SQLException {
        long id = rs.getLong("reflection_id");
        Integer spine = rs.getObject("spine_index") == null ? null : rs.getInt("spine_index");
        return new GraphNode("reflection:" + id, GraphNodeType.REFLECTION, id,
                shorten(rs.getString("reflection_content")), rs.getLong("book_id"), rs.getString("book_title"),
                rs.getString("reflection_chapter"), null, spine, 1);
    }

    private static GraphNode passageNode(ResultSet rs) throws SQLException {
        long id = rs.getLong("c_id");
        String excerpt = rs.getString("c_excerpt");
        Integer spine = rs.getObject("c_spine") == null ? null : rs.getInt("c_spine");
        return new GraphNode("passage:" + id, GraphNodeType.PASSAGE, id,
                shorten(excerpt != null && !excerpt.isBlank() ? excerpt : rs.getString("c_content")),
                rs.getLong("t_book"), rs.getString("t_title"), rs.getString("c_chapter"), null, spine, 1);
    }

    static String shorten(String text) {
        if (text == null) {
            return "";
        }
        String flat = text.replaceAll("\\s+", " ").strip();
        return flat.codePointCount(0, flat.length()) <= LABEL_LENGTH
                ? flat
                : flat.substring(0, flat.offsetByCodePoints(0, LABEL_LENGTH - 1)) + "…";
    }

    private static long currentUser() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }
}
