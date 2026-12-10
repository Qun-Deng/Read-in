package com.readingagent.modules.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.assistant.model.ToolResult;
import com.readingagent.modules.assistant.tool.ConceptGraphTool;
import com.readingagent.modules.assistant.tool.LibraryNoteSearchTool;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import io.jsonwebtoken.Jwts;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@Testcontainers
class AssistantToolsIntegrationTest {
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;
    @Autowired LibraryNoteSearchTool libraryNoteSearchTool;
    @Autowired ConceptGraphTool conceptGraphTool;

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    void searchesNotesBeyondFourHundredRowCapAndSupportsConceptVectorHybridRecall() throws Exception {
        long readerId = seedUser("tools_note_a_" + shortId());
        long strangerId = seedUser("tools_note_b_" + shortId());
        long bookId = seedBook(readerId, "沉思录");
        long strangerBookId = seedBook(strangerId, "他人的沉思录");

        long oldNoteId = jdbc.queryForObject("""
                INSERT INTO reading_notes (user_id, book_id, cfi, quote, content, color, chapter_title, created_at)
                VALUES (?, ?, 'epubcfi(/6/2)', '控制你能控制之事', '斯多葛主义克制与内在秩序', 'YELLOW', '卷一',
                        CURRENT_TIMESTAMP - INTERVAL '30 days')
                RETURNING id
                """, Long.class, readerId, bookId);

        long semanticOnlyNoteId = jdbc.queryForObject("""
                INSERT INTO reading_notes (user_id, book_id, cfi, quote, content, color, chapter_title, created_at)
                VALUES (?, ?, 'epubcfi(/6/3)', '荒原上的独行者', '没有直接出现检索词的旧笔记', 'BLUE', '卷二',
                        CURRENT_TIMESTAMP - INTERVAL '25 days')
                RETURNING id
                """, Long.class, readerId, bookId);

        // Seed 410 newer filler notes to exceed the former 400-row cap.
        jdbc.update("""
                INSERT INTO reading_notes (user_id, book_id, cfi, quote, content, color, chapter_title, created_at)
                SELECT ?, ?, 'epubcfi(/6/' || (10 + g) || ')', '普通划线内容 ' || g, '日常阅读记录 ' || g,
                       'YELLOW', '日常章节', CURRENT_TIMESTAMP
                FROM generate_series(1, 410) AS g
                """, readerId, bookId);

        // Stranger's matching note must never leak across tenants.
        jdbc.update("""
                INSERT INTO reading_notes (user_id, book_id, cfi, quote, content, color, chapter_title)
                VALUES (?, ?, 'epubcfi(/6/99)', '斯多葛主义克制', '其他用户的笔记', 'YELLOW', '卷一')
                """, strangerId, strangerBookId);

        // Link semanticOnlyNoteId to a concept with a unit vector along dimension 0.
        String unitVectorJson = objectMapper.writeValueAsString(unitVector(0));
        long conceptId = jdbc.queryForObject("""
                INSERT INTO knowledge_concepts (user_id, name, normalized_name, embedding)
                VALUES (?, '存在主义疏离', '存在主义疏离', CAST(? AS vector))
                RETURNING id
                """, Long.class, readerId, unitVectorJson);
        long sourceId = jdbc.queryForObject("""
                INSERT INTO knowledge_sources (user_id, book_id, source_type, note_id)
                VALUES (?, ?, 'NOTE', ?)
                RETURNING id
                """, Long.class, readerId, bookId, semanticOnlyNoteId);
        jdbc.update("""
                INSERT INTO knowledge_mentions (source_id, concept_id, user_id)
                VALUES (?, ?, ?)
                """, sourceId, conceptId, readerId);

        UserContext.setUserId(readerId);

        // 1. Lexical/pg_trgm search reaches the 30-day-old note beyond 410 newer rows.
        ToolResult lexicalResult = libraryNoteSearchTool.execute(
                new LibraryNoteSearchTool.Input("斯多葛主义克制", 5));
        assertThat(lexicalResult.evidence())
                .extracting(EvidenceItem::noteId)
                .contains(oldNoteId);
        assertThat(lexicalResult.evidence())
                .extracting(EvidenceItem::bookTitle)
                .doesNotContain("他人的沉思录");

        // 2. Hybrid search with EmbeddingClient recalls semanticOnlyNoteId via concept vector similarity.
        EmbeddingClient stubEmbedding = new EmbeddingClient() {
            @Override
            public List<float[]> embed(List<String> texts) {
                return List.of(unitVector(0));
            }

            @Override
            public String modelName() {
                return "stub-embedding";
            }

            @Override
            public int dimensions() {
                return 1536;
            }
        };
        LibraryNoteSearchTool hybridTool = new LibraryNoteSearchTool(
                jdbc, Optional.of(stubEmbedding), objectMapper);
        ToolResult semanticResult = hybridTool.execute(
                new LibraryNoteSearchTool.Input("异化感", 5));
        assertThat(semanticResult.evidence())
                .extracting(EvidenceItem::noteId)
                .contains(semanticOnlyNoteId);
    }

    @Test
    void conceptGraphToolTraversesActiveKnowledgeLinksAndFarEndEvidence() throws Exception {
        long readerId = seedUser("tools_graph_a_" + shortId());
        long strangerId = seedUser("tools_graph_b_" + shortId());
        long bookA = seedBook(readerId, "局外人");
        long bookB = seedBook(readerId, "夜航西飞");
        long strangerBook = seedBook(strangerId, "陌生人的书");

        long noteA = jdbc.queryForObject("""
                INSERT INTO reading_notes (user_id, book_id, cfi, quote, content, color, chapter_title)
                VALUES (?, ?, 'epubcfi(/6/4)', '今天妈妈死了', '默尔索式的孤独与疏离', 'YELLOW', '第一章')
                RETURNING id
                """, Long.class, readerId, bookA);
        long noteB = jdbc.queryForObject("""
                INSERT INTO reading_notes (user_id, book_id, cfi, quote, content, color, chapter_title)
                VALUES (?, ?, 'epubcfi(/6/6)', '夜间航行需要直面黑暗', '飞行员在云层之上的主动独处', 'BLUE', '第三章')
                RETURNING id
                """, Long.class, readerId, bookB);
        String chunkVector = objectMapper.writeValueAsString(unitVector(1));
        long chunkB = jdbc.queryForObject("""
                INSERT INTO book_chunks (
                    user_id, book_id, chunk_index, chapter_title, section_role, anchor_json, content,
                    embedding, embedding_model)
                VALUES (?, ?, 0, '第四章', 'BODY', '{"spineIndex": 4, "chapterTitle": "第四章"}'::jsonb,
                        '真正的自由往往伴随无人分担的清醒。', CAST(? AS vector), 'test-model')
                RETURNING id
                """, Long.class, readerId, bookB, chunkVector);
        long strangerNote = jdbc.queryForObject("""
                INSERT INTO reading_notes (user_id, book_id, cfi, quote, content, color, chapter_title)
                VALUES (?, ?, 'epubcfi(/6/8)', '他人的孤独', '不应跨租户泄露', 'YELLOW', '第一章')
                RETURNING id
                """, Long.class, strangerId, strangerBook);

        // Only noteA mentions concept "孤独"; noteB and chunkB are reachable via knowledge_links.
        long conceptId = jdbc.queryForObject("""
                INSERT INTO knowledge_concepts (user_id, name, normalized_name)
                VALUES (?, '孤独', '孤独')
                RETURNING id
                """, Long.class, readerId);
        long sourceA = jdbc.queryForObject("""
                INSERT INTO knowledge_sources (user_id, book_id, source_type, note_id)
                VALUES (?, ?, 'NOTE', ?)
                RETURNING id
                """, Long.class, readerId, bookA, noteA);
        jdbc.update("""
                INSERT INTO knowledge_mentions (source_id, concept_id, user_id)
                VALUES (?, ?, ?)
                """, sourceA, conceptId, readerId);

        // Active CONTRAST link: noteA -> noteB
        jdbc.update("""
                INSERT INTO knowledge_links (
                    user_id, source_note_id, source_book_id, target_type, target_note_id, target_book_id,
                    relation_type, explanation, confidence, origin, dedup_key)
                VALUES (?, ?, ?, 'NOTE', ?, ?, 'CONTRAST', '默尔索的被动疏离与飞行员的主动独处形成张力', 0.910, 'AUTO', ?)
                """, readerId, noteA, bookA, noteB, bookB, dedupKey("link-1"));

        // Active EXTENDS link: noteA -> chunkB
        jdbc.update("""
                INSERT INTO knowledge_links (
                    user_id, source_note_id, source_book_id, target_type, target_chunk_id, target_book_id,
                    relation_type, explanation, confidence, origin, dedup_key)
                VALUES (?, ?, ?, 'CHUNK', ?, ?, 'EXTENDS', '将孤独体验延伸到对自由与清醒的承担', 0.860, 'AUTO', ?)
                """, readerId, noteA, bookA, chunkB, bookB, dedupKey("link-2"));

        // Removed link must be ignored.
        jdbc.update("""
                INSERT INTO knowledge_links (
                    user_id, source_note_id, source_book_id, target_type, target_note_id, target_book_id,
                    relation_type, explanation, confidence, origin, dedup_key, removed_at)
                VALUES (?, ?, ?, 'NOTE', ?, ?, 'COMPLEMENT', '已删除的旧关联不应出现', 0.990, 'AUTO', ?, CURRENT_TIMESTAMP)
                """, readerId, noteA, bookA, noteB, bookB, dedupKey("link-removed"));

        // Stranger's link must be isolated.
        jdbc.update("""
                INSERT INTO knowledge_links (
                    user_id, source_note_id, source_book_id, target_type, target_note_id, target_book_id,
                    relation_type, explanation, confidence, origin, dedup_key)
                VALUES (?, ?, ?, 'NOTE', ?, ?, 'COMPLEMENT', '陌生人的孤独关联', 0.950, 'AUTO', ?)
                """, strangerId, strangerNote, strangerBook, strangerNote, strangerBook, dedupKey("stranger-link"));

        UserContext.setUserId(readerId);

        ToolResult detail = conceptGraphTool.execute(new ConceptGraphTool.Input("孤独"));
        assertThat(detail.facts())
                .anyMatch(fact -> fact.contains("对照/张力") && fact.contains("默尔索的被动疏离"))
                .anyMatch(fact -> fact.contains("延伸") && fact.contains("自由与清醒"))
                .noneMatch(fact -> fact.contains("已删除的旧关联"))
                .noneMatch(fact -> fact.contains("陌生人的孤独关联"));
        assertThat(detail.evidence())
                .anyMatch(item -> item.type() == EvidenceType.NOTE && Long.valueOf(noteA).equals(item.noteId()))
                .anyMatch(item -> item.type() == EvidenceType.NOTE && Long.valueOf(noteB).equals(item.noteId()))
                .anyMatch(item -> item.type() == EvidenceType.PASSAGE
                        && Long.valueOf(chunkB).equals(item.chunkId())
                        && Integer.valueOf(4).equals(item.spineIndex()));

        ToolResult overview = conceptGraphTool.execute(new ConceptGraphTool.Input(""));
        assertThat(overview.facts())
                .anyMatch(fact -> fact.contains("图谱概念「孤独」"))
                .anyMatch(fact -> fact.contains("图谱关联（对照/张力）") && fact.contains("《局外人》→《夜航西飞》"))
                .noneMatch(fact -> fact.contains("已删除的旧关联"))
                .noneMatch(fact -> fact.contains("陌生人的孤独关联"));
    }

    private long seedUser(String username) {
        return jdbc.queryForObject("""
                INSERT INTO users (username, password_hash)
                VALUES (?, 'test-hash')
                RETURNING id
                """, Long.class, username);
    }

    private long seedBook(long userId, String title) {
        String key = UUID.randomUUID().toString().replace("-", "");
        String hash = (key + key).substring(0, 64);
        return jdbc.queryForObject("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size)
                VALUES (?, ?, ?, ?, ?, 1024)
                RETURNING id
                """, Long.class, userId, title, title + ".epub", "books/" + userId + "/" + key + ".epub", hash);
    }

    private static float[] unitVector(int index) {
        float[] vector = new float[1536];
        vector[index] = 1.0f;
        return vector;
    }

    private static String dedupKey(String seed) {
        String hex = Integer.toHexString(seed.hashCode()) + UUID.randomUUID().toString().replace("-", "");
        return (hex + "0".repeat(64)).substring(0, 64);
    }

    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }
}
