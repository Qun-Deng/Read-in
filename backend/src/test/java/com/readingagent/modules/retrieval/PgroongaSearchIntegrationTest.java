package com.readingagent.modules.retrieval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.assistant.tool.LibraryNoteSearchTool;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.service.RagRetrievalService;
import com.readingagent.modules.retrieval.service.LexicalSearchCapability;
import com.readingagent.modules.retrieval.service.LibraryPassageRetrievalService;
import com.readingagent.testsupport.PostgresTestContainers;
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
 * End-to-end verification of the PGroonga-enabled PostgreSQL 17 image (infra/postgres/Dockerfile),
 * Flyway V28 index creation, and CJK full-text hybrid retrieval across books and notes.
 */
@SpringBootTest
@Testcontainers
@Transactional
class PgroongaSearchIntegrationTest {
    private static final String MODEL = "test-embedding";
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = PostgresTestContainers.pgVectorGroonga();

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
        registry.add("retrieval.passage-bigrams", () -> true);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired LexicalSearchCapability lexicalCapability;
    @Autowired RagRetrievalService ragRetrieval;
    @Autowired LibraryPassageRetrievalService libraryRetrieval;
    @Autowired LibraryNoteSearchTool noteSearchTool;
    @MockitoBean EmbeddingClient embeddingClient;

    private Long userId;

    @BeforeEach
    void setUp() {
        userId = jdbc.queryForObject(
                "INSERT INTO users (username, password_hash) VALUES (?, ?) RETURNING id",
                Long.class, "pgroonga_" + UUID.randomUUID().toString().substring(0, 8), "hash");
        UserContext.setUserId(userId);
        when(embeddingClient.modelName()).thenReturn(MODEL);
        when(embeddingClient.dimensions()).thenReturn(1536);
        // Orthogonal vector so recall must come from PGroonga lexical branch
        when(embeddingClient.embed(anyList())).thenReturn(List.of(vector(0f, 1f)));
    }

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Test
    void longQuestionsRecallPartialTermsWithAndWithoutVectorsButRespectTheReadingBound() throws Exception {
        Long bookId = seedBook(userId, "夜间图书馆");
        Long first = seedChunk(userId, bookId, 0, 1, "第一章", "BODY", "一路只有雨声。", vector(0f, 1f));
        Long second = seedChunk(userId, bookId, 1, 2, "第二章", "BODY", "管理员在夜间整理了书架。", vector(1f, 0f));
        String question = "管理员怎样整理书架？";
        assertThat(lexicalCapability.lexicalPassageQuery(question)).contains("管理 OR", "书架");
        assertThat(ragRetrieval.retrieve(bookId, question, 2, 0)).extracting(h -> h.chunkId()).containsExactly(first);
        assertThat(libraryRetrieval.search(question, null, 2)).extracting(h -> h.chunkId()).contains(second);
        // Separate edition: do not mutate the job already loaded in this MyBatis session.
        Long lexical = seedBook(userId, "纯词法版");
        seedChunk(userId, lexical, 0, 1, "第一章", "BODY", "一路只有雨声。", vector(0f, 1f));
        Long match = seedChunk(userId, lexical, 1, 2, "第二章", "BODY", "管理员在夜间整理了书架。", vector(1f, 0f));
        jdbc.update("UPDATE parse_jobs SET embedding_model='lexical-only' WHERE book_id=?", lexical);
        jdbc.update("UPDATE book_chunks SET embedding_model='lexical-only', embedding=NULL WHERE book_id=?", lexical);
        org.mockito.Mockito.clearInvocations(embeddingClient);
        assertThat(libraryRetrieval.search(question, bookId, 2)).extracting(h -> h.chunkId()).containsExactly(match);
        assertThat(ragRetrieval.retrieve(lexical, question, 1, null)).extracting(h -> h.chunkId()).containsExactly(match);
        assertThat(ragRetrieval.retrieve(lexical, question, 1, 0)).extracting(h -> h.chunkId()).doesNotContain(match);
        org.mockito.Mockito.verifyNoInteractions(embeddingClient);
    }

    @Test
    void detectsPgroongaExtensionAndRecallsChinesePassagesAndNotes() throws Exception {
        assertThat(lexicalCapability.isPgroongaAvailable()).isTrue();

        Long bookId = seedBook(userId, "局外人");
        Long matchingChunk = seedChunk(userId, bookId, 0, 1, "第一部 第三章", "BODY",
                "上午十一时，傍晚六时，萨拉玛诺老头都要牵狗散步。", vector(1f, 0f));
        seedChunk(userId, bookId, 1, 1, "第一部 第三章", "BODY",
                "今天天气晴朗，阳台上可以看见港口。", vector(0f, 1f));

        jdbc.update("""
                INSERT INTO reading_notes (user_id, book_id, cfi, quote, content, chapter_title, color)
                VALUES (?, ?, 'epubcfi(/6/2!/4/2)', '萨拉玛诺牵狗散步', '老头和老狗之间充满矛盾的依恋', '第三章', 'YELLOW')
                """, userId, bookId);

        var bookHits = ragRetrieval.retrieve(bookId, "萨拉玛诺 散步？", 3, null);
        assertThat(bookHits).extracting(h -> h.chunkId()).contains(matchingChunk);

        var libraryHits = libraryRetrieval.search("萨拉玛诺 牵狗", null, 3);
        assertThat(libraryHits).extracting(h -> h.chunkId()).contains(matchingChunk);

        var noteHits = noteSearchTool.execute(new LibraryNoteSearchTool.Input("矛盾 依恋", 5));
        assertThat(noteHits.evidence()).isNotEmpty();
        assertThat(noteHits.evidence().getFirst().text()).contains("萨拉玛诺");
    }

    private Long seedBook(Long ownerId, String title) {
        Long bookId = jdbc.queryForObject("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size)
                VALUES (?, ?, ?, ?, ?, 1024) RETURNING id
                """, Long.class, ownerId, title, title + ".epub",
                "test/" + UUID.randomUUID() + ".epub", UUID.randomUUID().toString().replace("-", "") + "0".repeat(32));
        jdbc.update("""
                INSERT INTO parse_jobs (user_id, book_id, status, total_chunks, embedding_model, pipeline_version)
                VALUES (?, ?, 'READY', 2, ?, 'v1')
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
