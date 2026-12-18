package com.readingagent.modules.graph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.readingagent.modules.graph.concept.ConceptExtractor;
import com.readingagent.modules.graph.index.ConceptIndexer;
import com.readingagent.modules.graph.index.KnowledgeSourceSavedEvent;
import com.readingagent.modules.graph.index.KnowledgeSourceType;
import com.readingagent.modules.graph.messaging.KnowledgeSourceHandler;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@Testcontainers
class ConceptIndexerIntegrationTest {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> "dGVzdC1zZWNyZXQtdGhhdC1pcy1sb25nLWVub3VnaC0xMjM0NTY3ODkw");
        registry.add("echo.outbox.enabled", () -> "false");
        registry.add("echo.worker.enabled", () -> "false");
    }

    @Autowired ConceptIndexer indexer;
    @Autowired KnowledgeSourceHandler handler;
    @Autowired com.readingagent.modules.graph.index.KnowledgeBackfill backfill;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean ConceptExtractor extractor;
    @MockitoBean EmbeddingClient embeddings;

    long user;
    long book;

    @BeforeEach
    void seed() throws Exception {
        user = jdbc.queryForObject("INSERT INTO users (username, password_hash) VALUES (?, 'x') RETURNING id",
                Long.class, "ci_" + UUID.randomUUID().toString().substring(0, 8));
        book = seedBook(user, "Concept book");
        when(embeddings.dimensions()).thenReturn(1536);
        // "自由意志" and "意志自由" embed to the same direction, everything else elsewhere.
        when(embeddings.embed(anyList())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(TransactionSynchronizationManager.isSynchronizationActive()).isFalse();
            String name = call.<List<String>>getArgument(0).getFirst();
            float[] vector = new float[1536];
            vector[name.contains("意志") ? 0 : Math.abs(name.hashCode() % 1000) + 1] = 1f;
            return List.of(vector);
        });
    }

    @Test
    void cancelledEmbeddingLeavesEventRetryableAndReplaySkipsInference() {
        long id = note("test snapshot", null);
        var event = new KnowledgeSourceSavedEvent("test:" + id, KnowledgeSourceType.NOTE, id, user);
        when(extractor.extract(contains("test snapshot"), anyInt())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(TransactionSynchronizationManager.isSynchronizationActive()).isFalse();
            return List.of("Concept");
        });
        org.mockito.Mockito.doThrow(new java.util.concurrent.CancellationException())
                .doAnswer(call -> {
                    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                    float[] v = new float[1536];
                    v[0] = 1;
                    return List.of(v);
                }).when(embeddings).embed(anyList());
        assertThatThrownBy(() -> handler.handle(event)).isInstanceOf(java.util.concurrent.CancellationException.class);
        assertThat(mentionCount(id)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM domain_event_consumptions WHERE event_key=?",
                Long.class, event.eventKey())).isZero();
        handler.handle(event);
        assertThat(mentionCount(id)).isOne();
        clearInvocations(extractor, embeddings);
        handler.handle(event);
        org.mockito.Mockito.verifyNoInteractions(extractor, embeddings);
    }

    @Test
    void corruptEmbeddingCannotReplaceExistingMentions() {
        long id = note("original", null);
        when(extractor.extract(contains("original"), anyInt())).thenReturn(List.of("before"));
        indexer.index(user, KnowledgeSourceType.NOTE, id);
        jdbc.update("UPDATE reading_notes SET quote='changed' WHERE id=?", id);
        when(extractor.extract(contains("changed"), anyInt())).thenReturn(List.of("after"));
        org.mockito.Mockito.doReturn(List.of(new float[3])).when(embeddings).embed(anyList());
        assertThatThrownBy(() -> indexer.index(user, KnowledgeSourceType.NOTE, id))
                .isInstanceOf(IllegalStateException.class);
        assertThat(conceptNames()).containsExactly("before");
    }

    @Test
    void indexesNotesOnceAndMergesSynonyms() {
        long first = note("人是否拥有自由意志？", null);
        when(extractor.extract(contains("自由意志"), anyInt())).thenReturn(List.of("「自由 意志」", "自由意志", "熵", " "));

        assertThat(indexer.index(user, KnowledgeSourceType.NOTE, first)).isTrue();
        assertThat(conceptNames()).containsExactlyInAnyOrder("自由 意志", "熵");
        assertThat(mentionCount(first)).isEqualTo(2);

        clearInvocations(extractor);
        indexer.index(user, KnowledgeSourceType.NOTE, first);
        verify(extractor, never()).extract(anyString(), anyInt());

        long second = note("意志自由只是幻觉", "批注");
        when(extractor.extract(contains("意志自由只是幻觉"), anyInt())).thenReturn(List.of("意志自由"));
        indexer.index(user, KnowledgeSourceType.NOTE, second);
        assertThat(conceptNames()).containsExactlyInAnyOrder("自由 意志", "熵");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(DISTINCT concept_id) FROM knowledge_mentions m
                JOIN knowledge_sources s ON s.id = m.source_id
                WHERE s.note_id IN (?, ?) AND m.concept_id = (SELECT id FROM knowledge_concepts WHERE user_id = ? AND name = '自由 意志')
                """, Long.class, first, second, user)).isEqualTo(1);
    }

    @Test
    void backfillsOldUnindexedSourcesAndSurvivesFailures() {
        long old = note("旧笔记谈到记忆", null);
        long failing = note("会失败的笔记", null);
        long fresh = note("刚写的笔记", null);
        jdbc.update("UPDATE knowledge_sources SET created_at = now() - interval '1 hour' WHERE note_id IN (?, ?)",
                old, failing);
        when(extractor.extract(contains("旧笔记"), anyInt())).thenReturn(List.of("记忆"));
        when(extractor.extract(contains("会失败"), anyInt()))
                .thenThrow(new com.readingagent.common.exception.BusinessException(502, "boom"));

        assertThat(backfill.runOnce()).isEqualTo(1);
        assertThat(conceptNames()).containsExactly("记忆");
        // The fresh note is left to its own outbox event.
        verify(extractor, never()).extract(contains("刚写的"), anyInt());
        assertThat(jdbc.queryForObject("SELECT indexed_at IS NULL FROM knowledge_sources WHERE note_id = ?",
                Boolean.class, fresh)).isTrue();
    }

    @Test
    void oldExtractionCannotOverwriteNewerCommittedMentions() throws Exception {
        long id=note("摘录","旧文本");
        var entered=new java.util.concurrent.CountDownLatch(1);
        var resume=new java.util.concurrent.CountDownLatch(1);
        when(extractor.extract(contains("旧文本"),anyInt())).thenAnswer(inv->{
            entered.countDown();
            assertThat(resume.await(15,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            return List.of("旧概念");
        });
        when(extractor.extract(contains("新文本"),anyInt())).thenReturn(List.of("新概念"));
        try (var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var stale=pool.submit(()->indexer.index(user,KnowledgeSourceType.NOTE,id));
            try {
                assertThat(entered.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                jdbc.update("UPDATE reading_notes SET content='新文本' WHERE id=?",id);
                assertThat(indexer.index(user,KnowledgeSourceType.NOTE,id)).isTrue();
            } finally { resume.countDown(); }
            assertThat(stale.get()).isFalse();
            assertThat(conceptNames()).containsExactly("新概念");
        }
    }

    @Test
    void reindexesEditedTextAndDropsOrphanConcepts() {
        long note = note("熵增是时间之箭", null);
        when(extractor.extract(contains("熵增"), anyInt())).thenReturn(List.of("熵"));
        indexer.index(user, KnowledgeSourceType.NOTE, note);

        jdbc.update("UPDATE reading_notes SET content = '其实在讲记忆' WHERE id = ?", note);
        when(extractor.extract(contains("记忆"), anyInt())).thenReturn(List.of("记忆"));
        indexer.index(user, KnowledgeSourceType.NOTE, note);

        assertThat(conceptNames()).containsExactly("记忆");
    }

    @Test
    void indexesReflectionsAndIgnoresDeletedSources() {
        long reflection = jdbc.queryForObject("""
                INSERT INTO reading_reflections (user_id, book_id, content) VALUES (?, ?, '读完想到孤独') RETURNING id
                """, Long.class, user, book);
        jdbc.update("INSERT INTO knowledge_sources (user_id, book_id, source_type, reflection_id) VALUES (?, ?, 'REFLECTION', ?)",
                user, book, reflection);
        when(extractor.extract(contains("孤独"), anyInt())).thenReturn(List.of("孤独"));

        assertThat(indexer.index(user, KnowledgeSourceType.REFLECTION, reflection)).isTrue();
        assertThat(conceptNames()).containsExactly("孤独");
        assertThat(indexer.index(user, KnowledgeSourceType.NOTE, 999_999L)).isFalse();
    }

    private long note(String quote, String content) {
        long id = jdbc.queryForObject("""
                INSERT INTO reading_notes (user_id, book_id, cfi, quote, content, color)
                VALUES (?, ?, 'epubcfi(/6/2)', ?, ?, 'YELLOW') RETURNING id
                """, Long.class, user, book, quote, content);
        jdbc.update("INSERT INTO knowledge_sources (user_id, book_id, source_type, note_id) VALUES (?, ?, 'NOTE', ?)",
                user, book, id);
        return id;
    }

    private List<String> conceptNames() {
        return jdbc.queryForList("SELECT name FROM knowledge_concepts WHERE user_id = ?", String.class, user);
    }

    private long mentionCount(long noteId) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM knowledge_mentions m JOIN knowledge_sources s ON s.id = m.source_id WHERE s.note_id = ?
                """, Long.class, noteId);
    }

    private Long seedBook(Long userId, String title) throws Exception {
        return jdbc.queryForObject("""
                INSERT INTO books (
                    user_id, title, original_filename, object_key, file_hash,
                    file_size, content_type, reading_status
                ) VALUES (?, ?, ?, ?, ?, 1024, 'application/epub+zip', 'UNREAD')
                RETURNING id
                """,
                Long.class, userId, title, title + ".epub",
                "books/" + userId + "/" + UUID.randomUUID() + ".epub",
                sha256(userId + ":" + title));
    }

    private String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private record AuthenticatedUser(Long id, String token) {
    }
}
