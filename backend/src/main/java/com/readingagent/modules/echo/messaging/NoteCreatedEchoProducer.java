package com.readingagent.modules.echo.messaging;

import com.readingagent.modules.note.event.NoteCreatedEvent;
import com.readingagent.modules.pipeline.config.RabbitMqNames;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class NoteCreatedEchoProducer {
    private final RabbitTemplate rabbitTemplate;
    private final long confirmTimeoutMs;

    public NoteCreatedEchoProducer(
            RabbitTemplate rabbitTemplate,
            @Value("${echo.outbox.confirm-timeout-ms:5000}") long confirmTimeoutMs) {
        if (confirmTimeoutMs < 1) {
            throw new IllegalArgumentException("Echo publisher confirm timeout must be positive");
        }
        this.rabbitTemplate = rabbitTemplate;
        this.confirmTimeoutMs = confirmTimeoutMs;
    }

    public void publish(NoteCreatedEvent event) {
        publish(RabbitMqNames.ECHO_ROUTING_KEY, event.eventKey(), event);
    }

    /** Publishes any domain event on the events exchange and waits for the broker confirm. */
    public void publish(String routingKey, String eventKey, Object event) {
        CorrelationData correlation = new CorrelationData(eventKey+":"+java.util.UUID.randomUUID());
        rabbitTemplate.convertAndSend(
                RabbitMqNames.ECHO_EXCHANGE,
                routingKey,
                event,
                correlation);
        try {
            CorrelationData.Confirm confirm = correlation.getFuture().get(
                    confirmTimeoutMs, TimeUnit.MILLISECONDS);
            if (confirm == null || !confirm.isAck()) {
                String reason = confirm == null ? "missing confirmation" : confirm.getReason();
                throw new IllegalStateException("Echo publish was not acknowledged: " + reason);
            }
            if (correlation.getReturned()!=null) throw new IllegalStateException("Event was returned as unroutable");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for Echo publish confirmation",
                    exception);
        } catch (ExecutionException | TimeoutException exception) {
            throw new IllegalStateException("Echo publish confirmation failed", exception);
        }
    }
}
