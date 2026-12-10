package com.readingagent.modules.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.chat.model.dto.ChatQuestionRequest;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.chat.model.vo.ChatMessageVO;
import com.readingagent.modules.chat.model.vo.ChatConversationVO;
import com.readingagent.modules.chat.model.vo.ChatSessionSummaryVO;
import com.readingagent.modules.chat.model.vo.ChatTurnVO;
import com.readingagent.modules.chat.service.ChatSessionService;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.context.ContextCitation;
import com.readingagent.modules.rag.context.ConversationMessage;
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
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Testcontainers
@Transactional
class ChatSessionPersistenceIntegrationTest {
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
    }

    @Autowired ChatSessionService chatSessions;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Test
    void persistsIdempotentScopedTurnsAndValidatedCitations() throws Exception {
        Long userA = seedUser();
        Long userB = seedUser();
        Long book = seedBook(userA);
        Long otherBook = seedBook(userB);
        Long chunk = seedChunk(userA, book, 0, "Supported passage");
        Long foreignChunk = seedChunk(userB, otherBook, 0, "Foreign passage");
        UserContext.setUserId(userA);
        UUID requestId = UUID.randomUUID();

        ChatTurnVO first = chatSessions.startTurn(book, new ChatQuestionRequest(null, requestId, "  question  ", null, null));

        assertThat(first.sessionId()).isPositive();
        assertThat(first.question().content()).isEqualTo("question");
        assertThat(first.answer()).isNull();
        assertThat(messageCount(userA, requestId)).isEqualTo(2);

        ChatTurnVO inFlight = chatSessions.startTurn(book, new ChatQuestionRequest(null, requestId, "question", null, null));
        assertThat(inFlight.sessionId()).isEqualTo(first.sessionId());
        assertThat(inFlight.answer()).isNotNull();
        assertThat(inFlight.answer().status()).isEqualTo("PENDING");
        assertThat(messageCount(userA, requestId)).isEqualTo(2);

        assertBusinessCode(() ->
                chatSessions.startTurn(book, new ChatQuestionRequest(null, requestId, "different question", null, null)), 409);

        ChatMessageVO answer = chatSessions.completeTurn(first.sessionId(), requestId,
                "Grounded answer [C1]",
                List.of(new ContextCitation("C1", chunk, book, "Supported passage",
                        new SourceAnchor("Chapter", 1, 0, "Supported passage"))));

        assertThat(answer.status()).isEqualTo("COMPLETED");
        assertThat(citationCount(answer.id())).isEqualTo(1);
        chatSessions.completeTurn(first.sessionId(), requestId, "Grounded answer [C1]",
                List.of(new ContextCitation("C1", chunk, book, "Supported passage",
                        new SourceAnchor("Chapter", 1, 0, "Supported passage"))));
        assertThat(messageCount(userA, requestId)).isEqualTo(2);
        assertThat(citationCount(answer.id())).isEqualTo(1);

        assertBusinessCode(() -> chatSessions.completeTurn(first.sessionId(), requestId,
                "Changed answer [C1]", List.of()), 409);
        assertBusinessCode(() -> chatSessions.completeTurn(first.sessionId(), requestId,
                "Foreign citation [C1]",
                List.of(new ContextCitation("C1", foreignChunk, otherBook, "Foreign passage",
                        new SourceAnchor("Chapter", 1, 0, "Foreign passage")))), 409);

        List<ChatMessageVO> messages = chatSessions.listMessages(first.sessionId());
        assertThat(messages).extracting(ChatMessageVO::role)
                .containsExactly("USER", "ASSISTANT");
        List<ChatSessionSummaryVO> sessions = chatSessions.listSessions(book);
        assertThat(sessions).singleElement().satisfies(session -> {
            assertThat(session.id()).isEqualTo(first.sessionId());
            assertThat(session.preview()).isEqualTo("question");
            assertThat(session.questionCount()).isEqualTo(1);
        });
        ChatConversationVO conversation = chatSessions.getConversation(book, first.sessionId());
        assertThat(conversation.messages()).extracting(message -> message.role())
                .containsExactly("USER", "ASSISTANT");
        assertThat(conversation.messages().getLast().citations())
                .extracting(citation -> citation.label())
                .containsExactly("C1");
        ChatTurnVO followUp = chatSessions.startTurn(
                book, new ChatQuestionRequest(first.sessionId(), UUID.randomUUID(),
                        "What follows from that?", null, null));
        List<ConversationMessage> history = chatSessions.recentCompletedMessages(
                first.sessionId(), followUp.question().id(), 4);
        assertThat(history).extracting(ConversationMessage::role)
                .containsExactly("USER", "ASSISTANT");
        assertThat(history).extracting(ConversationMessage::content)
                .containsExactly("question", "Grounded answer [C1]");

        UserContext.setUserId(userB);
        assertBusinessCode(() -> chatSessions.startTurn(book, new ChatQuestionRequest(null, UUID.randomUUID(), "question", null, null)), 404);
        assertBusinessCode(() -> chatSessions.listSessions(book), 404);
        assertBusinessCode(() -> chatSessions.getConversation(book, first.sessionId()), 404);
        assertBusinessCode(() -> chatSessions.recentCompletedMessages(first.sessionId(), null, 4), 404);
        assertBusinessCode(() -> chatSessions.listMessages(first.sessionId()), 404);
        assertBusinessCode(() -> chatSessions.listAnswerCitations(answer.id()), 404);
    }

    @Test
    void rejectsReusingARequestAcrossBooksAndCascadesBookDeletion() {
        Long user = seedUser();
        Long firstBook = seedBook(user);
        Long secondBook = seedBook(user);
        UserContext.setUserId(user);
        UUID requestId = UUID.randomUUID();
        ChatTurnVO turn = chatSessions.startTurn(firstBook, new ChatQuestionRequest(null, requestId, "question", null, null));

        assertBusinessCode(() ->
                chatSessions.startTurn(secondBook, new ChatQuestionRequest(null, requestId, "question", null, null)), 409);

        jdbc.update("DELETE FROM books WHERE id = ? AND user_id = ?", firstBook, user);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM chat_sessions WHERE id = ?",
                Long.class, turn.sessionId())).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM chat_messages WHERE request_id = ?",
                Long.class, requestId)).isZero();
    }

    @Test
    void releasesPendingReservationOnFailureAndAllowsSameRequestIdRetry() throws Exception {
        Long user = seedUser();
        Long book = seedBook(user);
        Long chunk = seedChunk(user, book, 0, "Retry passage");
        UserContext.setUserId(user);
        UUID requestId = UUID.randomUUID();

        ChatTurnVO initial = chatSessions.startTurn(
                book, new ChatQuestionRequest(null, requestId, "retry question", null, 1));
        assertThat(initial.answer()).isNull();

        ChatTurnVO concurrent = chatSessions.startTurn(
                book, new ChatQuestionRequest(initial.sessionId(), requestId, "retry question", null, 1));
        assertThat(concurrent.answer()).isNotNull();
        assertThat(concurrent.answer().status()).isEqualTo("PENDING");

        chatSessions.failTurn(initial.sessionId(), requestId, "Language model request timed out");

        ChatTurnVO reclaimed = chatSessions.startTurn(
                book, new ChatQuestionRequest(initial.sessionId(), requestId, "retry question", null, 1));
        assertThat(reclaimed.sessionId()).isEqualTo(initial.sessionId());
        assertThat(reclaimed.answer()).isNull();

        ChatMessageVO completed = chatSessions.completeTurn(
                initial.sessionId(),
                requestId,
                "Recovered answer [C1]",
                List.of(new ContextCitation("C1", chunk, book, "Retry passage",
                        new SourceAnchor("Chapter", 1, 0, "Retry passage"))));
        assertThat(completed.status()).isEqualTo("COMPLETED");
        assertThat(messageCount(user, requestId)).isEqualTo(2);
    }

    private void assertBusinessCode(Runnable action, int code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.getCode()).isEqualTo(code));
    }

    private Long seedUser() {
        return jdbc.queryForObject(
                "INSERT INTO users (username, password_hash) VALUES (?, 'test-hash') RETURNING id",
                Long.class, "chat_" + UUID.randomUUID().toString().substring(0, 8));
    }

    private Long seedBook(Long userId) {
        String key = UUID.randomUUID().toString().replace("-", "");
        return jdbc.queryForObject("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size)
                VALUES (?, 'Chat book', 'book.epub', ?, ?, 1024) RETURNING id
                """, Long.class, userId, "books/" + userId + "/" + key, key + key);
    }

    private Long seedChunk(Long userId, Long bookId, int index, String content) throws Exception {
        String key = UUID.randomUUID().toString().replace("-", "");
        SourceAnchor anchor = new SourceAnchor("Chapter", 1, index, content);
        String vector = "[" + String.join(",", Collections.nCopies(1536, "0")) + "]";
        return jdbc.queryForObject("""
                INSERT INTO book_chunks (
                    user_id, book_id, chunk_index, chapter_title, anchor_json,
                    content, embedding, embedding_model
                ) VALUES (?, ?, ?, 'Chapter', CAST(? AS jsonb), ?, CAST(? AS vector), 'test-model')
                RETURNING id
                """, Long.class, userId, bookId, index, json.writeValueAsString(anchor),
                content, vector);
    }

    private long messageCount(Long userId, UUID requestId) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM chat_messages
                WHERE user_id = ? AND request_id = ?
                """, Long.class, userId, requestId);
    }

    private long citationCount(Long messageId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM chat_message_citations WHERE message_id = ?",
                Long.class, messageId);
    }
}
