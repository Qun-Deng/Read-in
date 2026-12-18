package com.readingagent.modules.graph.community;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.scheduling.TaskCancellation;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.cache.GraphVersionCache;
import com.readingagent.modules.graph.GraphWork;
import com.readingagent.modules.graph.community.CommunitySummarizer.CommunitySummary;
import com.readingagent.modules.graph.community.CommunitySummarizer.SummaryInput;
import com.readingagent.modules.graph.community.LouvainCommunityDetector.DetectedCommunity;
import com.readingagent.modules.graph.community.LouvainCommunityDetector.DetectionResult;
import com.readingagent.modules.graph.community.LouvainCommunityDetector.WeightedEdge;
import com.readingagent.modules.graph.query.GraphCommunityVO;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Builds and serves GraphRAG concept communities for a reader using weighted Louvain community
 * detection and fingerprint-cached cross-book theme summaries.
 */
@Service
public class GraphCommunityService {
    private static final double MIN_VECTOR_SIMILARITY = 0.72;

    private final NamedParameterJdbcTemplate jdbc;
    private final CommunitySummarizer summarizer;
    private final double resolution;
    private final GraphVersionCache graphVersionCache;
    private final GraphWork work;

    public GraphCommunityService(
            NamedParameterJdbcTemplate jdbc,
            GraphWork work,
            CommunitySummarizer summarizer,
            @Value("${graph.community.resolution:1.0}") double resolution,
            Optional<GraphVersionCache> graphVersionCache) {
        this.jdbc = jdbc;
        this.work = work;
        this.summarizer = summarizer;
        this.resolution = resolution > 0 ? resolution : 1.0;
        this.graphVersionCache = graphVersionCache == null ? null : graphVersionCache.orElse(null);
    }

    public List<GraphCommunityVO> rebuildCurrentUser() {
        return rebuildForUser(currentUser());
    }

    @Transactional(readOnly = true)
    public List<GraphCommunityVO> listCurrentUser() {
        return listCommunities(currentUser());
    }

    public List<GraphCommunityVO> rebuildForUser(long userId) {
        TaskCancellation.check();
        Long caller = UserContext.getUserId();
        if (caller != null && caller != userId) throw new BusinessException(403, "Reader mismatch");
        List<Revision> before = revisions(userId, false);
        var userParam = new MapSqlParameterSource("userId", userId);
        Map<Long, String> conceptNames = new LinkedHashMap<>();
        jdbc.query("""
                SELECT DISTINCT c.id, c.name
                FROM knowledge_concepts c
                JOIN knowledge_mentions m ON m.concept_id = c.id AND m.user_id = c.user_id
                WHERE c.user_id = :userId
                ORDER BY c.id
                """, userParam, rs -> {
            conceptNames.put(rs.getLong("id"), rs.getString("name"));
        });

        List<WeightedEdge> edges = conceptNames.isEmpty() ? List.of() : buildAffinityEdges(userId);
        DetectionResult detection = new LouvainCommunityDetector(resolution)
                .detect(conceptNames.keySet(), edges);

        // Cache existing summaries by fingerprint so unchanged communities cost zero LLM calls.
        Map<String, CommunitySummary> cachedByFingerprint = new HashMap<>();
        jdbc.query("""
                SELECT fingerprint, title, summary
                FROM knowledge_communities
                WHERE user_id = :userId
                """, userParam, rs -> {
            cachedByFingerprint.put(
                    rs.getString("fingerprint"),
                    new CommunitySummary(rs.getString("title"), rs.getString("summary")));
        });

        // Preload concept -> book titles, concept -> note ids, and active links touching concepts.
        Map<Long, LinkedHashSet<String>> conceptBooks = loadConceptBooks(userId);
        Map<Long, LinkedHashSet<Long>> conceptNotes = loadConceptNotes(userId);
        List<LinkContext> activeLinks = loadActiveLinks(userId);
        Map<Long, String> noteExcerpts = loadNoteExcerpts(userId);

        if (!before.equals(revisions(userId, false))) return loadCommunities(userId);

        List<Draft> drafts = new ArrayList<>();
        for (DetectedCommunity community : detection.communities()) {
            TaskCancellation.check();
            List<Long> memberIds = community.memberIds();
            List<String> memberNames = memberIds.stream()
                    .map(conceptNames::get)
                    .filter(name -> name != null && !name.isBlank())
                    .toList();

            LinkedHashSet<String> books = new LinkedHashSet<>();
            Set<Long> noteIds = new LinkedHashSet<>();
            for (Long cid : memberIds) {
                books.addAll(conceptBooks.getOrDefault(cid, new LinkedHashSet<>()));
                noteIds.addAll(conceptNotes.getOrDefault(cid, new LinkedHashSet<>()));
            }

            List<String> linkExplanations = new ArrayList<>();
            TreeSet<Long> relatedLinkIds = new TreeSet<>();
            for (LinkContext link : activeLinks) {
                if (noteIds.contains(link.sourceNoteId())
                        || (link.targetNoteId() != null && noteIds.contains(link.targetNoteId()))) {
                    relatedLinkIds.add(link.id());
                    linkExplanations.add("《%s》→《%s》（%s）：%s".formatted(
                            link.sourceBook(), link.targetBook(), relationLabel(link.relationType()), link.explanation()));
                }
            }

            List<String> sampleNotes = noteIds.stream()
                    .map(noteExcerpts::get)
                    .filter(text -> text != null && !text.isBlank())
                    .limit(5)
                    .toList();

            SummaryInput input = new SummaryInput(memberNames, List.copyOf(books), List.copyOf(linkExplanations), sampleNotes);
            String fingerprint = fingerprint(memberIds, relatedLinkIds, input);
            CommunitySummary summary = cachedByFingerprint.get(fingerprint);
            if (summary == null) {
                if (TransactionSynchronizationManager.isActualTransactionActive()) {
                    // Only the deterministic singleton path can run inside a caller's transaction.
                    if (memberNames.size() >= 2) throw new IllegalStateException("Rebuild outside the caller transaction");
                    summary = SpringAiCommunitySummarizer.deterministicSummary(input);
                } else {
                    GraphWork.requireOutsideTransaction();
                    summary = summarizer.summarize(input);
                }
            }
            drafts.add(new Draft(community, input, fingerprint, summary));
        }

        var result = work.commit(() -> {
            GraphWork.lockReader(jdbc.getJdbcOperations(), userId);
            if (!before.equals(revisions(userId, true))) return null;
            return replace(userId, drafts, detection.modularity());
        });
        if (result == null) return loadCommunities(userId);
        if (graphVersionCache != null) graphVersionCache.bump(userId);
        return result;
    }

    private record Draft(DetectedCommunity community, SummaryInput input, String fingerprint, CommunitySummary summary) {}

    private List<GraphCommunityVO> replace(long userId, List<Draft> drafts, double modularity) {
        jdbc.update("DELETE FROM knowledge_communities WHERE user_id = :userId",
                new MapSqlParameterSource("userId", userId));
        List<GraphCommunityVO> persisted = new ArrayList<>(drafts.size());
        for (Draft draft : drafts) {
            TaskCancellation.check();
            var community = draft.community();
            var memberIds = community.memberIds();
            var books = draft.input().bookTitles();
            var summary = draft.summary();

            Long communityId = jdbc.queryForObject("""
                    INSERT INTO knowledge_communities (
                        user_id, community_index, title, summary, concept_count, book_count,
                        modularity_score, fingerprint)
                    VALUES (:userId, :idx, :title, :summary, :conceptCount, :bookCount, :modularity, :fingerprint)
                    RETURNING id
                    """, new MapSqlParameterSource()
                    .addValue("userId", userId)
                    .addValue("idx", community.index())
                    .addValue("title", summary.title())
                    .addValue("summary", summary.summary())
                    .addValue("conceptCount", memberIds.size())
                    .addValue("bookCount", books.size())
                    .addValue("modularity", modularity)
                    .addValue("fingerprint", draft.fingerprint()), Long.class);

            jdbc.batchUpdate("""
                    INSERT INTO knowledge_community_members (community_id, concept_id, user_id, centrality)
                    VALUES (:communityId, :conceptId, :userId, :centrality)
                    """, memberIds.stream().map(id -> new MapSqlParameterSource()
                    .addValue("communityId", communityId)
                    .addValue("conceptId", id)
                    .addValue("userId", userId)
                    .addValue("centrality", community.centrality().getOrDefault(id, 0.0)))
                    .toArray(MapSqlParameterSource[]::new));

            persisted.add(new GraphCommunityVO(
                    communityId,
                    community.index(),
                    summary.title(),
                    summary.summary(),
                    memberIds.size(),
                    books.size(),
                    modularity,
                    draft.input().concepts(),
                    books));
        }

        return List.copyOf(persisted);
    }

    private record Revision(String kind, long id, long ref, String version) {}

    // Compare actual PostgreSQL row versions across nodes, including previous rebuilds. The
    // final pass also protects inputs edited outside the graph writer lock (notes/books/links).
    private List<Revision> revisions(long userId, boolean lock) {
        String share = lock ? " FOR SHARE" : "";
        String sql = """
                WITH notes AS (
                    SELECT id, xmin::text AS version FROM reading_notes
                    WHERE user_id=:userId AND id IN (SELECT note_id FROM knowledge_sources WHERE user_id=:userId)
                    %1$s
                ), titles AS (
                    SELECT id, title FROM books WHERE user_id=:userId AND id IN (
                        SELECT book_id FROM knowledge_sources WHERE user_id=:userId
                        UNION SELECT source_book_id FROM knowledge_links WHERE user_id=:userId
                        UNION SELECT target_book_id FROM knowledge_links WHERE user_id=:userId)
                    %1$s
                ), links AS (
                    SELECT id, xmin::text AS version FROM knowledge_links WHERE user_id=:userId %1$s
                )
                SELECT 'n', id, 0, version FROM notes
                UNION ALL SELECT 'b', id, 0, title FROM titles
                UNION ALL SELECT 'l', id, 0, version FROM links
                UNION ALL SELECT 's', id, 0, xmin::text FROM knowledge_sources WHERE user_id=:userId
                UNION ALL SELECT 'c', id, 0, xmin::text FROM knowledge_concepts WHERE user_id=:userId
                UNION ALL SELECT 'm', source_id, concept_id, xmin::text FROM knowledge_mentions WHERE user_id=:userId
                UNION ALL SELECT 'g', id, 0, xmin::text FROM knowledge_communities WHERE user_id=:userId
                ORDER BY 1, 2, 3
                """.formatted(share);
        return jdbc.query(sql, new MapSqlParameterSource("userId", userId), (rs, i) ->
                new Revision(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getString(4)));
    }

    @Transactional(readOnly = true)
    public List<GraphCommunityVO> listCommunities(long userId) {
        if (graphVersionCache != null) {
            return graphVersionCache.getOrLoad(userId, "graph_communities", "list", () -> loadCommunities(userId));
        }
        return loadCommunities(userId);
    }

    private List<GraphCommunityVO> loadCommunities(long userId) {
        var params = new MapSqlParameterSource("userId", userId);
        List<CommunityRow> rows = jdbc.query("""
                SELECT id, community_index, title, summary, concept_count, book_count, modularity_score
                FROM knowledge_communities
                WHERE user_id = :userId
                ORDER BY book_count DESC, concept_count DESC, community_index ASC
                """, params, (rs, i) -> new CommunityRow(
                rs.getLong("id"),
                rs.getInt("community_index"),
                rs.getString("title"),
                rs.getString("summary"),
                rs.getInt("concept_count"),
                rs.getInt("book_count"),
                rs.getDouble("modularity_score")));
        if (rows.isEmpty()) {
            return List.of();
        }

        Map<Long, List<String>> conceptsByComm = new HashMap<>();
        jdbc.query("""
                SELECT cm.community_id, c.name
                FROM knowledge_community_members cm
                JOIN knowledge_concepts c ON c.id = cm.concept_id AND c.user_id = cm.user_id
                WHERE cm.user_id = :userId
                ORDER BY cm.centrality DESC, c.id ASC
                """, params, rs -> {
            conceptsByComm.computeIfAbsent(rs.getLong("community_id"), ignored -> new ArrayList<>())
                    .add(rs.getString("name"));
        });

        Map<Long, LinkedHashSet<String>> booksByComm = new HashMap<>();
        jdbc.query("""
                SELECT DISTINCT cm.community_id, b.title
                FROM knowledge_community_members cm
                JOIN knowledge_mentions m ON m.concept_id = cm.concept_id AND m.user_id = cm.user_id
                JOIN knowledge_sources s ON s.id = m.source_id AND s.user_id = cm.user_id
                JOIN books b ON b.id = s.book_id AND b.user_id = cm.user_id
                WHERE cm.user_id = :userId
                ORDER BY b.title ASC
                """, params, rs -> {
            booksByComm.computeIfAbsent(rs.getLong("community_id"), ignored -> new LinkedHashSet<>())
                    .add(rs.getString("title"));
        });

        return rows.stream()
                .map(row -> new GraphCommunityVO(
                        row.id(),
                        row.communityIndex(),
                        row.title(),
                        row.summary(),
                        row.conceptCount(),
                        row.bookCount(),
                        row.modularityScore(),
                        conceptsByComm.getOrDefault(row.id(), List.of()),
                        List.copyOf(booksByComm.getOrDefault(row.id(), new LinkedHashSet<>()))))
                .toList();
    }

    @Transactional(readOnly = true)
    public Map<Long, Long> conceptToCommunityMap(long userId) {
        if (graphVersionCache != null) {
            return graphVersionCache.getOrLoad(userId, "graph_communities", "concept_map",
                    () -> loadConceptToCommunityMap(userId));
        }
        return loadConceptToCommunityMap(userId);
    }

    private Map<Long, Long> loadConceptToCommunityMap(long userId) {
        Map<Long, Long> map = new HashMap<>();
        jdbc.query("""
                SELECT concept_id, community_id
                FROM knowledge_community_members
                WHERE user_id = :userId
                """, new MapSqlParameterSource("userId", userId), rs -> {
            map.put(rs.getLong("concept_id"), rs.getLong("community_id"));
        });
        return map;
    }

    private List<WeightedEdge> buildAffinityEdges(long userId) {
        var params = new MapSqlParameterSource("userId", userId)
                .addValue("minSim", MIN_VECTOR_SIMILARITY);
        List<WeightedEdge> edges = new ArrayList<>();

        // 1. Same-note/reflection co-occurrence (strongest local bond).
        jdbc.query("""
                SELECT m1.concept_id AS c1, m2.concept_id AS c2, COUNT(*) * 2.0 AS w
                FROM knowledge_mentions m1
                JOIN knowledge_mentions m2 ON m2.source_id = m1.source_id AND m2.user_id = m1.user_id
                     AND m1.concept_id < m2.concept_id
                WHERE m1.user_id = :userId
                GROUP BY m1.concept_id, m2.concept_id
                """, params, rs -> {
            edges.add(new WeightedEdge(rs.getLong("c1"), rs.getLong("c2"), rs.getDouble("w")));
        });

        // 2. Same-book co-occurrence (normalized by sqrt(book concept count) to prevent hairball collapse).
        jdbc.query("""
                WITH book_concepts AS (
                    SELECT DISTINCT s.book_id, m.concept_id
                    FROM knowledge_mentions m
                    JOIN knowledge_sources s ON s.id = m.source_id AND s.user_id = m.user_id
                    WHERE m.user_id = :userId
                ),
                book_sizes AS (
                    SELECT book_id, COUNT(*) AS cnt FROM book_concepts GROUP BY book_id
                )
                SELECT bc1.concept_id AS c1, bc2.concept_id AS c2,
                       SUM(0.6 / GREATEST(1.0, sqrt(bs.cnt::double precision))) AS w
                FROM book_concepts bc1
                JOIN book_concepts bc2 ON bc2.book_id = bc1.book_id AND bc1.concept_id < bc2.concept_id
                JOIN book_sizes bs ON bs.book_id = bc1.book_id
                GROUP BY bc1.concept_id, bc2.concept_id
                """, params, rs -> {
            edges.add(new WeightedEdge(rs.getLong("c1"), rs.getLong("c2"), rs.getDouble("w")));
        });

        // 3. Cross-note knowledge_links bridges (COMPLEMENT / CONTRAST / EXTENDS).
        jdbc.query("""
                SELECT LEAST(m1.concept_id, m2.concept_id) AS c1,
                       GREATEST(m1.concept_id, m2.concept_id) AS c2,
                       SUM(CASE WHEN l.relation_type = 'CONTRAST' THEN 3.0 ELSE 2.5 END) AS w
                FROM knowledge_links l
                JOIN knowledge_sources s1 ON s1.note_id = l.source_note_id AND s1.user_id = l.user_id
                JOIN knowledge_mentions m1 ON m1.source_id = s1.id AND m1.user_id = l.user_id
                JOIN knowledge_sources s2 ON s2.note_id = l.target_note_id AND s2.user_id = l.user_id
                JOIN knowledge_mentions m2 ON m2.source_id = s2.id AND m2.user_id = l.user_id
                WHERE l.user_id = :userId AND l.removed_at IS NULL AND l.target_type = 'NOTE'
                  AND m1.concept_id <> m2.concept_id
                GROUP BY 1, 2
                """, params, rs -> {
            edges.add(new WeightedEdge(rs.getLong("c1"), rs.getLong("c2"), rs.getDouble("w")));
        });

        // 4. Concept embedding cosine affinity when concept vectors exist.
        jdbc.query("""
                SELECT c1.id AS c1, c2.id AS c2, (1.0 - (c1.embedding <=> c2.embedding)) * 2.0 AS w
                FROM knowledge_concepts c1
                JOIN knowledge_concepts c2 ON c2.user_id = c1.user_id AND c1.id < c2.id
                WHERE c1.user_id = :userId
                  AND c1.embedding IS NOT NULL
                  AND c2.embedding IS NOT NULL
                  AND (1.0 - (c1.embedding <=> c2.embedding)) >= :minSim
                """, params, rs -> {
            edges.add(new WeightedEdge(rs.getLong("c1"), rs.getLong("c2"), rs.getDouble("w")));
        });

        return edges;
    }

    private Map<Long, LinkedHashSet<String>> loadConceptBooks(long userId) {
        Map<Long, LinkedHashSet<String>> map = new HashMap<>();
        jdbc.query("""
                SELECT DISTINCT m.concept_id, b.title
                FROM knowledge_mentions m
                JOIN knowledge_sources s ON s.id = m.source_id AND s.user_id = m.user_id
                JOIN books b ON b.id = s.book_id AND b.user_id = m.user_id
                WHERE m.user_id = :userId
                ORDER BY b.title ASC
                """, new MapSqlParameterSource("userId", userId), rs -> {
            map.computeIfAbsent(rs.getLong("concept_id"), ignored -> new LinkedHashSet<>())
                    .add(rs.getString("title"));
        });
        return map;
    }

    private Map<Long, LinkedHashSet<Long>> loadConceptNotes(long userId) {
        Map<Long, LinkedHashSet<Long>> map = new HashMap<>();
        jdbc.query("""
                SELECT DISTINCT m.concept_id, s.note_id
                FROM knowledge_mentions m
                JOIN knowledge_sources s ON s.id = m.source_id AND s.user_id = m.user_id
                WHERE m.user_id = :userId AND s.note_id IS NOT NULL
                ORDER BY m.concept_id, s.note_id
                """, new MapSqlParameterSource("userId", userId), rs -> {
            map.computeIfAbsent(rs.getLong("concept_id"), ignored -> new LinkedHashSet<>())
                    .add(rs.getLong("note_id"));
        });
        return map;
    }

    private List<LinkContext> loadActiveLinks(long userId) {
        return jdbc.query("""
                SELECT l.id, l.source_note_id, l.target_note_id, l.relation_type, l.explanation,
                       sb.title AS source_book, tb.title AS target_book
                FROM knowledge_links l
                JOIN books sb ON sb.id = l.source_book_id AND sb.user_id = l.user_id
                JOIN books tb ON tb.id = l.target_book_id AND tb.user_id = l.user_id
                WHERE l.user_id = :userId AND l.removed_at IS NULL
                ORDER BY COALESCE(l.confidence, 0.5) DESC, l.id DESC
                """, new MapSqlParameterSource("userId", userId), (rs, i) -> new LinkContext(
                rs.getLong("id"),
                rs.getLong("source_note_id"),
                rs.getObject("target_note_id") == null ? null : rs.getLong("target_note_id"),
                rs.getString("relation_type"),
                rs.getString("explanation"),
                rs.getString("source_book"),
                rs.getString("target_book")));
    }

    private Map<Long, String> loadNoteExcerpts(long userId) {
        Map<Long, String> map = new HashMap<>();
        jdbc.query("""
                SELECT id, concat_ws(' — ', NULLIF(quote, ''), NULLIF(content, '')) AS text
                FROM reading_notes
                WHERE user_id = :userId
                """, new MapSqlParameterSource("userId", userId), rs -> {
            String text = rs.getString("text");
            if (text != null && !text.isBlank()) {
                map.put(rs.getLong("id"), text.length() <= 160 ? text : text.substring(0, 160));
            }
        });
        return map;
    }

    private static String fingerprint(List<Long> conceptIds, Set<Long> linkIds, SummaryInput input) {
        StringBuilder raw = new StringBuilder().append(conceptIds).append(linkIds);
        for (var group : List.of(input.concepts(), input.bookTitles(), input.linkExplanations(), input.sampleNotes())) {
            raw.append('|').append(group.size()).append(':');
            for (String field : group) raw.append(field.length()).append(':').append(field);
        }
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(raw.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String relationLabel(String type) {
        if (type == null) return "关联";
        return switch (type) {
            case "COMPLEMENT" -> "互补";
            case "CONTRAST" -> "对照";
            case "EXTENDS" -> "延伸";
            default -> type;
        };
    }

    private static long currentUser() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }

    private record CommunityRow(
            Long id,
            int communityIndex,
            String title,
            String summary,
            int conceptCount,
            int bookCount,
            double modularityScore) {
    }

    private record LinkContext(
            long id,
            long sourceNoteId,
            Long targetNoteId,
            String relationType,
            String explanation,
            String sourceBook,
            String targetBook) {
    }
}
