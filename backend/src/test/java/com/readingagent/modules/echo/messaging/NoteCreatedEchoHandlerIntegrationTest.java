package com.readingagent.modules.echo.messaging;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.echo.service.CrossBookEchoService;
import com.readingagent.modules.graph.GraphWork;
import com.readingagent.modules.note.event.NoteCreatedEvent;
import io.jsonwebtoken.Jwts;
import java.util.Base64;
import java.util.List;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

@SpringBootTest
@Testcontainers
class NoteCreatedEchoHandlerIntegrationTest {
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
    }

    @Autowired NoteCreatedEchoHandler handler;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean CrossBookEchoService echoService;

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Test
    void lostLeaseAndFailedWriteDoNotConsumeTheDelivery() {
        NoteCreatedEvent event = NoteCreatedEvent.of(103L, 7L);
        org.mockito.Mockito.when(echoService.prepare(103L)).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            jdbc.update("UPDATE scheduler_leases SET lease_until=now() WHERE task_name=?",
                    NoteCreatedEchoHandler.CONSUMER_NAME + ":" + event.eventKey());
            return (GraphWork.Prepared<Integer>) () -> { throw new AssertionError("Lost lease reached writer"); };
        });
        assertThatThrownBy(() -> handler.handle(event)).isInstanceOf(java.util.concurrent.CancellationException.class);
        assertThat(consumptionCount(event.eventKey())).isZero();
        doReturn((GraphWork.Prepared<Integer>) () -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(consumptionCount(event.eventKey())).isOne();
            throw new IllegalStateException("late failure");
        }).when(echoService).prepare(103L);
        assertThatThrownBy(() -> handler.handle(event)).hasMessage("late failure");
        assertThat(consumptionCount(event.eventKey())).isZero();
    }

    @Test
    void claimsOnceAndRollsBackClaimWhenGenerationFails() {
        NoteCreatedEvent delivered = new NoteCreatedEvent("note-created:101", 101L, 7L);
        doReturn((GraphWork.Prepared<Integer>) () -> 0).when(echoService).prepare(101L);

        handler.handle(delivered);
        handler.handle(delivered);

        verify(echoService).prepare(101L);
        assertThat(consumptionCount(delivered.eventKey())).isEqualTo(1);

        NoteCreatedEvent retried = new NoteCreatedEvent("note-created:102", 102L, 7L);
        doThrow(new IllegalStateException("model timeout"))
                .when(echoService).prepare(102L);

        assertThatThrownBy(() -> handler.handle(retried))
                .isInstanceOf(IllegalStateException.class);
        assertThat(consumptionCount(retried.eventKey())).isZero();
        assertThat(UserContext.getUserId()).isNull();

        doReturn((GraphWork.Prepared<Integer>) () -> 0).when(echoService).prepare(102L);
        handler.handle(retried);
        assertThat(consumptionCount(retried.eventKey())).isEqualTo(1);
    }

    private long consumptionCount(String eventKey) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM domain_event_consumptions
                WHERE consumer_name = ? AND event_key = ?
                """, Long.class, NoteCreatedEchoHandler.CONSUMER_NAME, eventKey);
    }
}
