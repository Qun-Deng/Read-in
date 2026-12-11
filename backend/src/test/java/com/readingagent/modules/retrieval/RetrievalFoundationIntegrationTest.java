package com.readingagent.modules.retrieval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.assistant.tool.LibraryNoteSearchTool;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.service.RagRetrievalService;
import com.readingagent.modules.retrieval.model.ReadingPositionQuery;
import com.readingagent.modules.retrieval.service.LexicalSearchCapability;
import com.readingagent.modules.retrieval.service.LibraryPassageRetrievalService;
import com.readingagent.modules.retrieval.service.ReadingPositionResolver;
import io.jsonwebtoken.Jwts;
import java.util.Base64;
import java.util.List;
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
import static org.mockito.Mockito.when;

/**
 * Verifies V27/V28 migrations, spoiler-safe first-mention lookup, ReadingPositionResolver,
 * and shared library passage retrieval against PostgreSQL 17.
 */
@SpringBootTest
@Testcontainers
@Transactional
class RetrievalFoundationIntegrationTest {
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
    @Autowired RagRetrievalService ragRetrieval;
    @Autowired LibraryPassageRetrievalService libraryRetrieval;
    @Autowired ReadingPositionResolver positionResolver;
    @Autowired LexicalSearchCapability lexicalCapability;
    @Autowired LibraryNoteSearchTool noteSearchTool;
    @MockitoBean EmbeddingClient embeddingClient;

    private Long userId;

    @BeforeEach
    void setUp() {
        userId = jdbc.queryForObject(
                "INSERT INTO users (username, password_hash) VALUES (?, ?) RETURNING id",
                Long.class, "ret_" + UUID.randomUUID().toString().substring(0, 8), "hash");
        UserContext.setUserId(userId);
        when(embeddingClient.modelName()).thenReturn(MODEL);
        when(embeddingClient.dimensions()).thenReturn(1536);
        when(embeddingClient.embed(anyList())).thenReturn(List.of(vector(1f, 0f)));
    }

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Test
    void v27TablesAreReadyAndFirstMentionRespectsSpoilerGuardAndReadingOrder() throws Exception {
        Long bookId = seedBook(userId, "局外人");
        // Front matter spoiler mentions the character and the ending
        seedChunk(userId, bookId, 0, 1, "导读", "FRONT_MATTER",
                "导读：萨拉玛诺在后文出庭作证，莫尔索最终被判处死刑。", vector(1f, 0f));
        Long first = seedChunk(userId, bookId, 1, 2, "第一部 第三章", "BODY",
                "萨拉玛诺住在楼梯尽头，养着一只患皮肤病的老猎犬。", vector(0f, 1f));
        Long second = seedChunk(userId, bookId, 2, 2, "第一部 第三章", "BODY",
                "上午十一时，傍晚六时，萨拉玛诺都要牵狗散步。", vector(0f, 1f));
        Long third = seedChunk(userId, bookId, 3, 3, "第一部 第四章", "BODY",
                "萨拉玛诺的老狗在广场走失了，他回来后在房间里低声哭泣。", vector(0f, 1f));
        Long fourth = seedChunk(userId, bookId, 4, 3, "第一部 第四章", "BODY",
                "莫尔索隔着墙壁听见萨拉玛诺仍在抽泣。", vector(0f, 1f));
        // Unread spoiler in later chapter
        seedChunk(userId, bookId, 5, 4, "第二部 第三章", "BODY",
                "庭审时萨拉玛诺作为证人走上法庭为莫尔索辩护。", vector(1f, 0f));

        Integer maxChunkIndex = positionResolver.resolveMaxChunkIndex(userId,
                ReadingPositionQuery.of(bookId, 3, "隔着墙壁听见萨拉玛诺仍在抽泣", null, true));
        assertThat(maxChunkIndex).isEqualTo(4);

        var mentions = ragRetrieval.findFirstMentions(bookId, "萨拉玛诺", maxChunkIndex, 1, 1);

        assertThat(mentions).extracting(m -> m.chunkId()).containsExactly(first, fourth);
        assertThat(mentions).noneMatch(m -> m.content().contains("死刑") || m.content().contains("庭审"));
        assertThat(second).isNotNull();
        assertThat(third).isNotNull();

        // Verify V27 tables accept valid inserts
        jdbc.update("""
                INSERT INTO book_chapter_digests
                    (user_id, book_id, spine_index, chapter_title, section_role, content_hash, summary, key_entities, char_count)
                VALUES (?, ?, 2, '第一部 第三章', 'BODY', repeat('a', 64), '本章介绍了邻居萨拉玛诺和雷蒙。', ARRAY['萨拉玛诺','雷蒙'], 1200)
                """, userId, bookId);
        jdbc.update("""
                INSERT INTO reader_memory_briefs (user_id, version, content_md, token_count)
                VALUES (?, 1, '# 显式偏好\n- 偏好无剧透伴读', 24)
                """, userId);

        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM book_chapter_digests WHERE user_id = ? AND book_id = ?",
                Integer.class, userId, bookId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT version FROM reader_memory_briefs WHERE user_id = ?",
                Long.class, userId)).isEqualTo(1L);
    }

    @Test
    void sharedLibraryRetrievalSearchesAcrossBooksWithoutEchoDependency() throws Exception {
        Long bookA = seedBook(userId, "局外人");
        Long bookB = seedBook(userId, "西线无战事");
        seedChunk(userId, bookA, 0, 1, "第一章", "BODY", "强烈的阳光照在海滩上。", vector(1f, 0f));
        seedChunk(userId, bookB, 0, 1, "第一章", "BODY", "战壕里的炮火声彻夜不停。", vector(0f, 1f));

        var matches = libraryRetrieval.search("海滩", null, 5);

        assertThat(matches).isNotEmpty();
        assertThat(matches.getFirst().bookTitle()).isEqualTo("局外人");
        assertThat(lexicalCapability.isPgroongaAvailable()).isFalse();
    }

    private Long seedBook(Long ownerId, String title) {
        Long bookId = jdbc.queryForObject("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size)
                VALUES (?, ?, ?, ?, ?, 1024) RETURNING id
                """, Long.class, ownerId, title, title + ".epub",
                "test/" + UUID.randomUUID() + ".epub", UUID.randomUUID().toString().replace("-", "") + "0".repeat(32));
        jdbc.update("""
                INSERT INTO parse_jobs (user_id, book_id, status, total_chunks, embedding_model, pipeline_version)
                VALUES (?, ?, 'READY', 10, ?, 'v1')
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
