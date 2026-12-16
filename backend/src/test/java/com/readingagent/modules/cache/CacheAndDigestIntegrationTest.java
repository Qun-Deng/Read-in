package com.readingagent.modules.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.assistant.tool.ConceptGraphTool;
import com.readingagent.modules.assistant.tool.LibraryNoteSearchTool;
import com.readingagent.modules.graph.community.GraphCommunityService;
import com.readingagent.modules.memory.service.MemoryService;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.pipeline.parser.SectionRole;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.service.RagRetrievalService;
import com.readingagent.modules.retrieval.digest.ChapterDigestGenerator;
import com.readingagent.modules.retrieval.digest.ChapterDigestGenerator.ChapterSource;
import com.readingagent.modules.retrieval.digest.ChapterDigestGenerator.GeneratedDigest;
import com.readingagent.modules.retrieval.digest.ChapterDigestService;
import com.readingagent.modules.retrieval.digest.ChapterDigestVO;
import com.readingagent.modules.retrieval.model.ReadingPositionQuery;
import com.readingagent.modules.retrieval.service.LibraryPassageRetrievalService;
import com.readingagent.modules.retrieval.service.ReadingPositionResolver;
import io.jsonwebtoken.Jwts;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Integration verification for Phase 1.2:
 * - L1 QueryEmbeddingCache shared across passage retrieval, note search, and memory recall
 * - L3 ChapterChunkCache & L4 FirstMention cache + explicit eviction
 * - L3 GraphVersionCache invalidation on graph community rebuild
 * - L2 lazy on-demand {@code book_chapter_digests} with SHA-256 content_hash hit & stale regeneration
 */
@SpringBootTest
@Testcontainers
@Transactional
class CacheAndDigestIntegrationTest {
    private static final String MODEL = "test-embedding";
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired QueryEmbeddingCache queryEmbeddingCache;
    @Autowired ChapterChunkCache chapterChunkCache;
    @Autowired GraphVersionCache graphVersionCache;
    @Autowired RagRetrievalService ragRetrieval;
    @Autowired LibraryPassageRetrievalService libraryRetrieval;
    @Autowired LibraryNoteSearchTool noteSearchTool;
    @Autowired MemoryService memoryService;
    @Autowired ReadingPositionResolver positionResolver;
    @Autowired ConceptGraphTool conceptGraphTool;
    @Autowired GraphCommunityService graphCommunityService;
    @Autowired ChapterDigestService chapterDigestService;

    @MockitoBean EmbeddingClient embeddingClient;
    @MockitoBean ChapterDigestGenerator digestGenerator;

    private Long userId;

    @BeforeEach
    void setUp() {
        queryEmbeddingCache.invalidateAll();
        chapterChunkCache.invalidateAll();
        graphVersionCache.invalidateAll();

        userId = jdbc.queryForObject(
                "INSERT INTO users (username, password_hash) VALUES (?, ?) RETURNING id",
                Long.class, "cache_" + UUID.randomUUID().toString().substring(0, 8), "hash");
        UserContext.setUserId(userId);

        when(embeddingClient.modelName()).thenReturn(MODEL);
        when(embeddingClient.dimensions()).thenReturn(1536);
        when(embeddingClient.queryInstruction()).thenReturn("");
        when(embeddingClient.embed(anyList())).thenReturn(List.of(vector(1f, 0f)));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void sharesL1QueryEmbeddingAcrossRagLibraryNotesAndMemory() throws Exception {
        Long bookId = seedBook(userId, "局外人");
        seedChunk(userId, bookId, 0, 1, "第一章", "BODY", "萨拉玛诺牵着老狗每天散步。", vector(1f, 0f));

        long hitsBefore = queryEmbeddingCache.stats().hitCount();
        ragRetrieval.retrieve(bookId, "萨拉玛诺 散步", 3, null);
        libraryRetrieval.search("  萨拉玛诺   散步 ", null, 3);
        noteSearchTool.execute(new LibraryNoteSearchTool.Input("萨拉玛诺 散步", 5));
        memoryService.loadForTurn(userId, 999L, "萨拉玛诺 散步");

        verify(embeddingClient, times(1)).embed(anyList());
        assertThat(queryEmbeddingCache.stats().hitCount() - hitsBefore).isEqualTo(3L);
    }

    @Test
    void reusesL3ChapterCacheAndL4FirstMentionAndEvictsOnBookDelete() throws Exception {
        Long bookId = seedBook(userId, "三体");
        seedChunk(userId, bookId, 0, 1, "第一章", "BODY", "汪淼见到了史强警官。", vector(1f, 0f));
        seedChunk(userId, bookId, 1, 1, "第一章", "BODY", "史强点起一根烟说道。", vector(1f, 0f));

        long chHitsBefore = chapterChunkCache.chapterStats().hitCount();
        long fmHitsBefore = chapterChunkCache.firstMentionStats().hitCount();

        Integer resolved = positionResolver.resolveGuarded(userId,
                new ReadingPositionQuery(bookId, null, 1, "汪淼见到了史强警官")).chunk();
        assertThat(resolved).isEqualTo(0);

        var full = ragRetrieval.retrieveChapterForLongContext(bookId, 1, 1, 6000);
        var partial = ragRetrieval.retrieveChapterForLongContext(bookId, 1, 0, 6000);
        assertThat(full).hasSize(2);
        assertThat(partial).hasSize(1);
        assertThat(chapterChunkCache.chapterStats().hitCount() - chHitsBefore).isEqualTo(2L);

        var fm1 = ragRetrieval.findFirstMentions(bookId, "史强", 1, 1, 1);
        var fm2 = ragRetrieval.findFirstMentions(bookId, " 史强 ", 1, 1, 1);
        assertThat(fm1).hasSize(2);
        assertThat(fm2).hasSize(2);
        assertThat(chapterChunkCache.firstMentionStats().hitCount() - fmHitsBefore).isEqualTo(1L);

        chapterChunkCache.evictBook(userId, bookId);
        long missesBeforeReload = chapterChunkCache.chapterStats().missCount();
        ragRetrieval.retrieveChapterForLongContext(bookId, 1, 1, 6000);
        assertThat(chapterChunkCache.chapterStats().missCount()).isEqualTo(missesBeforeReload + 1);
    }

    @Test
    void graphVersionCacheInvalidatesAfterCommunityRebuild() {
        Long bookId = seedBook(userId, "哲学导论");
        Long noteId = jdbc.queryForObject("""
                INSERT INTO reading_notes (user_id, book_id, cfi, quote, content, chapter_title, color)
                VALUES (?, ?, 'epubcfi(/6/2!/4/2)', '自由意志', '关于自由意志的思考', '第一章', 'YELLOW')
                RETURNING id
                """, Long.class, userId, bookId);
        Long sourceId = jdbc.queryForObject("""
                INSERT INTO knowledge_sources (user_id, book_id, source_type, note_id, indexed_at)
                VALUES (?, ?, 'NOTE', ?, now()) RETURNING id
                """, Long.class, userId, bookId, noteId);
        Long conceptId = jdbc.queryForObject("""
                INSERT INTO knowledge_concepts (user_id, name, normalized_name)
                VALUES (?, '自由意志', '自由意志') RETURNING id
                """, Long.class, userId);
        jdbc.update("INSERT INTO knowledge_mentions (source_id, concept_id, user_id) VALUES (?, ?, ?)",
                sourceId, conceptId, userId);

        long hitsBefore = graphVersionCache.stats().hitCount();
        var first = conceptGraphTool.execute(new ConceptGraphTool.Input(""));
        var second = conceptGraphTool.execute(new ConceptGraphTool.Input(""));
        assertThat(first.facts()).isEqualTo(second.facts());
        assertThat(graphVersionCache.stats().hitCount()).isGreaterThan(hitsBefore);

        long versionBefore = graphVersionCache.currentVersion(userId);
        graphCommunityService.rebuildForUser(userId);
        assertThat(graphVersionCache.currentVersion(userId)).isGreaterThan(versionBefore);

        var afterRebuild = conceptGraphTool.execute(new ConceptGraphTool.Input(""));
        assertThat(afterRebuild.facts()).anyMatch(fact -> fact.contains("思想主题簇"));
    }

    @Test
    void lazyChapterDigestsCacheByContentHashRespectSpoilerBoundaryAndRegenerateOnChange() throws Exception {
        Long bookId = seedBook(userId, "局外人");
        seedChunk(userId, bookId, 0, 1, "导读", "FRONT_MATTER", "剧透导读：默尔索最终被判死刑。", vector(1f, 0f));
        Long ch1Chunk = seedChunk(userId, bookId, 1, 2, "第一章", "BODY", "默尔索收到母亲去世的电报前往养老院。", vector(1f, 0f));
        seedChunk(userId, bookId, 2, 3, "第二章", "BODY", "默尔索在海滩遇到玛丽并看了一部喜剧电影。", vector(1f, 0f));

        when(digestGenerator.generateBatch(anyString(), anyList())).thenAnswer(invocation -> {
            List<ChapterSource> batch = invocation.getArgument(1);
            Map<Integer, GeneratedDigest> map = new LinkedHashMap<>();
            for (ChapterSource src : batch) {
                map.put(src.spineIndex(), new GeneratedDigest(
                        src.spineIndex(),
                        "摘要[" + src.spineIndex() + "]: " + src.chapterTitle(),
                        List.of("默尔索", "实体" + src.spineIndex())));
            }
            return map;
        });

        // 1. Spoiler-safe up to spine 2: excludes FRONT_MATTER spine 1 and unread spine 3
        var online = chapterDigestService.onlineOutline(userId, bookId, 2, true);
        assertThat(online).extracting(ChapterDigestVO::spineIndex).containsExactly(2);
        verify(digestGenerator, never()).generateBatch(anyString(), anyList());
        List<ChapterDigestVO> upTo2 = chapterDigestService.listOrGenerateUpToSpine(bookId, 2);
        assertThat(upTo2).hasSize(1);
        assertThat(upTo2.getFirst().spineIndex()).isEqualTo(2);
        assertThat(upTo2.getFirst().sectionRole()).isEqualTo(SectionRole.BODY);
        assertThat(upTo2.getFirst().keyEntities()).containsExactly("默尔索", "实体2");
        verify(digestGenerator, times(1)).generateBatch(anyString(), anyList());

        // 2. Second identical call hits PostgreSQL content_hash cache with 0 LLM calls
        clearInvocations(digestGenerator);
        List<ChapterDigestVO> cachedUpTo2 = chapterDigestService.listOrGenerateUpToSpine(bookId, 2);
        assertThat(cachedUpTo2).isEqualTo(upTo2);
        assertThat(chapterDigestService.onlineOutline(userId, bookId, 2, true)).isEqualTo(upTo2);
        verify(digestGenerator, never()).generateBatch(anyString(), anyList());

        // 3. Advancing to spine 3 generates ONLY spine 3
        clearInvocations(digestGenerator);
        List<ChapterDigestVO> upTo3 = chapterDigestService.listOrGenerateUpToSpine(bookId, 3);
        assertThat(upTo3).extracting(ChapterDigestVO::spineIndex).containsExactly(2, 3);
        verify(digestGenerator, times(1)).generateBatch(anyString(), org.mockito.ArgumentMatchers.argThat(
                list -> list.size() == 1 && list.getFirst().spineIndex() == 3));

        // 4. Updating spine 2 content invalidates only spine 2's content_hash
        clearInvocations(digestGenerator);
        jdbc.update("UPDATE book_chunks SET content = '默尔索在养老院守灵一夜。' WHERE id = ?", ch1Chunk);
        List<ChapterDigestVO> afterEdit = chapterDigestService.listOrGenerateUpToSpine(bookId, 3);
        assertThat(afterEdit).extracting(ChapterDigestVO::spineIndex).containsExactly(2, 3);
        assertThat(afterEdit.getFirst().contentHash()).isNotEqualTo(upTo2.getFirst().contentHash());
        assertThat(afterEdit.get(1).contentHash()).isEqualTo(upTo3.get(1).contentHash());
        verify(digestGenerator, times(1)).generateBatch(anyString(), org.mockito.ArgumentMatchers.argThat(
                list -> list.size() == 1 && list.getFirst().spineIndex() == 2));

        // 5. Unbounded whole-book request includes FRONT_MATTER spine 1 (generates only missing spine 1)
        clearInvocations(digestGenerator);
        List<ChapterDigestVO> wholeBook = chapterDigestService.listOrGenerateUpToSpine(userId, bookId, null, false);
        assertThat(wholeBook).extracting(ChapterDigestVO::spineIndex).containsExactly(1, 2, 3);
        verify(digestGenerator, times(1)).generateBatch(anyString(), org.mockito.ArgumentMatchers.argThat(
                list -> list.size() == 1 && list.getFirst().spineIndex() == 1));
    }

    private Long seedBook(Long ownerId, String title) {
        String key = UUID.randomUUID().toString().replace("-", "");
        Long bookId = jdbc.queryForObject("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size)
                VALUES (?, ?, ?, ?, ?, 1024) RETURNING id
                """, Long.class, ownerId, title, title + ".epub", "test/" + key + ".epub", key + key);
        jdbc.update("""
                INSERT INTO parse_jobs (user_id, book_id, status, total_chunks, embedding_model, pipeline_version)
                VALUES (?, ?, 'READY', 3, ?, 'v1')
                """, ownerId, bookId, MODEL);
        return bookId;
    }

    private Long seedChunk(Long ownerId, Long bookId, int chunkIndex, int spineIndex,
                           String chapterTitle, String sectionRole, String content, float[] embedding) throws Exception {
        SourceAnchor anchor = new SourceAnchor(chapterTitle, spineIndex, chunkIndex,
                content.substring(0, Math.min(20, content.length())));
        return jdbc.queryForObject("""
                INSERT INTO book_chunks
                    (user_id, book_id, chunk_index, chapter_title, section_role, anchor_json, content, embedding, embedding_model)
                VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), ?, CAST(? AS vector), ?)
                RETURNING id
                """, Long.class, ownerId, bookId, chunkIndex, chapterTitle, sectionRole,
                json.writeValueAsString(anchor), content, json.writeValueAsString(embedding), MODEL);
    }

    private static float[] vector(float first, float second) {
        float[] v = new float[1536];
        v[0] = first;
        v[1] = second;
        return v;
    }
}
