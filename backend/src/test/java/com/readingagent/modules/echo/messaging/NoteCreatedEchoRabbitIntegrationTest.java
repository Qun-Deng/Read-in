package com.readingagent.modules.echo.messaging;

import com.readingagent.modules.echo.service.CrossBookEchoService;
import com.readingagent.modules.graph.GraphWork;
import com.readingagent.modules.note.event.NoteCreatedEvent;
import com.readingagent.modules.pipeline.config.RabbitMqNames;
import io.jsonwebtoken.Jwts;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@SpringBootTest(properties = {
        "spring.rabbitmq.listener.simple.auto-startup=true",
        "spring.rabbitmq.template.mandatory=true",
        "spring.rabbitmq.listener.simple.retry.max-attempts=2",
        "spring.rabbitmq.listener.simple.retry.initial-interval=100ms",
        "spring.rabbitmq.listener.simple.retry.max-interval=200ms",
        "pipeline.rabbit.initialize-on-startup=true",
        "echo.worker.enabled=true",
        "echo.outbox.enabled=false"
})
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class NoteCreatedEchoRabbitIntegrationTest {
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @Container
    static final GenericContainer<?> RABBITMQ =
            new GenericContainer<>("rabbitmq:4.1-management")
                    .withEnv("RABBITMQ_DEFAULT_USER", "echo_test")
                    .withEnv("RABBITMQ_DEFAULT_PASS", "echo_test_password")
                    .withExposedPorts(5672)
                    .waitingFor(Wait.forListeningPort());

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.rabbitmq.host", RABBITMQ::getHost);
        registry.add("spring.rabbitmq.port", () -> RABBITMQ.getMappedPort(5672));
        registry.add("spring.rabbitmq.username", () -> "echo_test");
        registry.add("spring.rabbitmq.password", () -> "echo_test_password");
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
    }

    @Autowired RabbitTemplate rabbitTemplate;
    @Autowired NoteCreatedEchoProducer producer;
    @Autowired AmqpAdmin amqpAdmin;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean CrossBookEchoService echoService;

    @BeforeEach
    void resetMessagingState() {
        reset(echoService);
        purgeQueues();
    }

    @AfterEach
    void cleanMessagingState() {
        purgeQueues();
        jdbc.update("""
                DELETE FROM domain_event_consumptions
                WHERE event_key LIKE 'note-created:3%'
                """);
    }

    @Test
    void exchangeAckCannotHideMissingQueueBinding() {
        org.assertj.core.api.Assertions.assertThatThrownBy(()->producer.publish("missing.route",
                "note-created:305",new NoteCreatedEvent("note-created:305",305L,7L)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("unroutable");
    }

    @Test
    void consumesDuplicateDeliveriesOnlyOnce() {
        NoteCreatedEvent event = new NoteCreatedEvent("note-created:301", 301L, 7L);
        doReturn((GraphWork.Prepared<Integer>) () -> 0).when(echoService).prepare(301L);

        publish(event);
        publish(event);

        await(Duration.ofSeconds(10), () -> consumptionCount(event.eventKey()) == 1);
        verify(echoService, times(1)).prepare(301L);
    }

    @Test
    void retriesTransientFailureAndDeadLettersPoisonDelivery() {
        NoteCreatedEvent event = new NoteCreatedEvent("note-created:302", 302L, 7L);
        doThrow(new IllegalStateException("model timeout"))
                .when(echoService).prepare(302L);

        publish(event);

        Message deadLetter = awaitDeadLetter(Duration.ofSeconds(10));
        assertThat(deadLetter.getMessageProperties().getReceivedRoutingKey())
                .isEqualTo(RabbitMqNames.ECHO_DEAD_LETTER_ROUTING_KEY);
        verify(echoService, times(2)).prepare(302L);
        assertThat(consumptionCount(event.eventKey())).isZero();
    }

    private void publish(NoteCreatedEvent event) {
        rabbitTemplate.convertAndSend(
                RabbitMqNames.ECHO_EXCHANGE,
                RabbitMqNames.ECHO_ROUTING_KEY,
                event);
    }

    private void purgeQueues() {
        amqpAdmin.purgeQueue(RabbitMqNames.ECHO_QUEUE, false);
        amqpAdmin.purgeQueue(RabbitMqNames.ECHO_DEAD_LETTER_QUEUE, false);
    }

    private long consumptionCount(String eventKey) {
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM domain_event_consumptions
                WHERE consumer_name = ? AND event_key = ?
                """, Long.class, NoteCreatedEchoHandler.CONSUMER_NAME, eventKey);
        return count == null ? 0 : count;
    }

    private Message awaitDeadLetter(Duration timeout) {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            Message message = rabbitTemplate.receive(RabbitMqNames.ECHO_DEAD_LETTER_QUEUE, 100);
            if (message != null) {
                return message;
            }
        }
        fail("Echo message was not dead-lettered within " + timeout);
        return null;
    }

    private void await(Duration timeout, CheckedCondition condition) {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            if (condition.evaluate()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                fail("Interrupted while waiting for Echo message handling");
            }
        }
        fail("Condition was not met within " + timeout);
    }

    @FunctionalInterface
    private interface CheckedCondition {
        boolean evaluate();
    }
}
