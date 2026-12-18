package com.readingagent.modules.echo;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.echo.model.EchoEvidenceBundle;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import io.jsonwebtoken.Jwts;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;

@SpringBootTest
@Testcontainers
class CrossBookEchoSkillIntegrationTest {
    private static final String MODEL = "test-embedding";
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
    }

    @Autowired CrossBookEchoSkill skill;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @MockitoBean EmbeddingClient embeddingClient;

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Test
    void gathersRelatedNotesFromTheUsersBooksAndPassagesFromOtherBooks() throws Exception {
        Long user = seedUser();
        Long otherUser = seedUser();
        Long sourceBook = seedBook(user, "Systems");
        Long relatedBook = seedBook(user, "Feedback");
        Long isolatedBook = seedBook(user, "Own Book");
        Long foreignBook = seedBook(otherUser, "Foreign Book");
        Long sourceNote = seedNote(user, sourceBook,
                "Complex systems depend on feedback loops",
                "Feedback changes system behavior");
        Long relatedNote = seedNote(user, relatedBook,
                "Feedback loops make complex systems adaptive",
                "This complements the source thought");
        seedNote(user, isolatedBook, "Gardening in spring", null);
        Long sameBookNote = seedNote(user, sourceBook,
                "Feedback loops keep complex systems stable", null);
        seedNote(otherUser, foreignBook,
                "Complex systems depend on feedback loops", null);
        Long relatedChunk = seedChunk(user, relatedBook,
                "Complex systems use feedback to adapt to change");
        seedChunk(user, sourceBook, "Complex systems depend on feedback loops");
        seedChunk(otherUser, foreignBook,
                "Complex systems use feedback to adapt to change");
        UserContext.setUserId(user);
        when(embeddingClient.modelName()).thenReturn(MODEL);
        when(embeddingClient.dimensions()).thenReturn(1536);
        when(embeddingClient.embed(anyList())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return List.of(vector(1, 0));
        });

        EchoEvidenceBundle evidence = skill.collect(sourceNote);

        assertThat(evidence.source().noteId()).isEqualTo(sourceNote);
        assertThat(evidence.relatedNotes()).extracting(note -> note.noteId())
                .contains(relatedNote, sameBookNote)
                .doesNotContain(sourceNote);
        assertThat(evidence.relatedNotes()).extracting(note -> note.bookId())
                .doesNotContain(foreignBook);
        assertThat(evidence.relatedChunks()).extracting(chunk -> chunk.chunkId())
                .contains(relatedChunk);
        assertThat(evidence.relatedChunks()).extracting(chunk -> chunk.bookId())
                .doesNotContain(sourceBook, foreignBook);
    }

    @Test
    void returnsEmptyEvidenceWhenNothingElseIsIndexedOrRelated() {
        Long user = seedUser();
        Long sourceBook = seedBook(user, "Only Book");
        Long sourceNote = seedNote(
                user, sourceBook, "A solitary observation", "Nothing else is indexed");
        UserContext.setUserId(user);
        when(embeddingClient.modelName()).thenReturn(MODEL);
        when(embeddingClient.dimensions()).thenReturn(1536);
        when(embeddingClient.embed(anyList())).thenReturn(List.of(vector(1, 0)));

        EchoEvidenceBundle evidence = skill.collect(sourceNote);

        assertThat(evidence.source().noteId()).isEqualTo(sourceNote);
        assertThat(evidence.relatedNotes()).isEmpty();
        assertThat(evidence.relatedChunks()).isEmpty();
    }

    private Long seedUser() {
        return jdbc.queryForObject(
                "INSERT INTO users (username, password_hash) VALUES (?, 'test-hash') RETURNING id",
                Long.class, "echo_" + UUID.randomUUID().toString().substring(0, 8));
    }

    private Long seedBook(Long userId, String title) {
        String key = UUID.randomUUID().toString().replace("-", "");
        return jdbc.queryForObject("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size)
                VALUES (?, ?, 'book.epub', ?, ?, 1024) RETURNING id
                """, Long.class, userId, title, "books/" + userId + "/" + key, key + key);
    }

    private Long seedNote(Long userId, Long bookId, String quote, String content) {
        return jdbc.queryForObject("""
                INSERT INTO reading_notes (
                    user_id, book_id, cfi, quote, content, color, chapter_title
                ) VALUES (?, ?, 'epubcfi(/6/2!/4/2)', ?, ?, 'YELLOW', 'Chapter')
                RETURNING id
                """, Long.class, userId, bookId, quote, content);
    }

    private Long seedChunk(Long userId, Long bookId, String content) throws Exception {
        jdbc.update("""
                INSERT INTO parse_jobs (user_id, book_id, status, embedding_model)
                VALUES (?, ?, 'READY', ?)
                ON CONFLICT (book_id) DO UPDATE
                SET status = 'READY', embedding_model = EXCLUDED.embedding_model
                """, userId, bookId, MODEL);
        Integer nextIndex = jdbc.queryForObject("""
                SELECT COALESCE(MAX(chunk_index), -1) + 1
                FROM book_chunks WHERE user_id = ? AND book_id = ?
                """, Integer.class, userId, bookId);
        SourceAnchor anchor = new SourceAnchor("Chapter", 1, nextIndex, content);
        return jdbc.queryForObject("""
                INSERT INTO book_chunks (
                    user_id, book_id, chunk_index, chapter_title, anchor_json,
                    content, embedding, embedding_model
                ) VALUES (?, ?, ?, 'Chapter', CAST(? AS jsonb), ?, CAST(? AS vector), ?)
                RETURNING id
                """, Long.class, userId, bookId, nextIndex, json.writeValueAsString(anchor),
                content, vectorJson(1, 0), MODEL);
    }

    private float[] vector(float first, float second) {
        float[] vector = new float[1536];
        vector[0] = first;
        vector[1] = second;
        return vector;
    }

    private String vectorJson(float first, float second) throws Exception {
        return json.writeValueAsString(vector(first, second));
    }
}
