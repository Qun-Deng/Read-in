package com.readingagent.modules.event.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.echo.messaging.NoteCreatedEchoProducer;
import com.readingagent.modules.note.event.NoteCreatedEvent;
import io.jsonwebtoken.Jwts;
import java.time.OffsetDateTime;
import java.util.Base64;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

@SpringBootTest
@Testcontainers
class DomainOutboxPublisherIntegrationTest {
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
    }

    @Autowired DomainOutboxPublisher publisher;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @MockitoBean NoteCreatedEchoProducer producer;

    @Test
    void publishesDueRowsAndSchedulesBrokerFailureForRetry() throws Exception {
        insert("note-created:201", 201L, 7L);

        publisher.publishPending();

        verify(producer).publish(new NoteCreatedEvent("note-created:201", 201L, 7L));
        var published = jdbc.queryForMap("""
                SELECT status, published_at, last_error FROM domain_outbox
                WHERE event_key = 'note-created:201'
                """);
        assertThat(published.get("status")).isEqualTo("PUBLISHED");
        assertThat(published.get("published_at")).isNotNull();
        assertThat(published.get("last_error")).isNull();

        insert("note-created:202", 202L, 7L);
        doThrow(new IllegalStateException("broker unavailable")).when(producer).publish(any());
        OffsetDateTime before = OffsetDateTime.now().minusSeconds(1);

        publisher.publishPending();

        var failed = jdbc.queryForMap("""
                SELECT status, attempts, next_attempt_at, last_error FROM domain_outbox
                WHERE event_key = 'note-created:202'
                """);
        assertThat(failed.get("status")).isEqualTo("PENDING");
        assertThat(failed.get("attempts")).isEqualTo(1);
        assertThat(failed.get("last_error").toString()).contains("broker unavailable");
        OffsetDateTime retryAt = jdbc.queryForObject("""
                SELECT next_attempt_at FROM domain_outbox
                WHERE event_key = 'note-created:202'
                """, OffsetDateTime.class);
        assertThat(retryAt).isAfter(before.plusSeconds(4));
    }

    private void insert(String eventKey, Long noteId, Long userId) throws Exception {
        jdbc.update("""
                INSERT INTO domain_outbox (event_key, event_type, payload)
                VALUES (?, 'NOTE_CREATED', CAST(? AS jsonb))
                """, eventKey, json.writeValueAsString(
                new NoteCreatedEvent(eventKey, noteId, userId)));
    }
}
