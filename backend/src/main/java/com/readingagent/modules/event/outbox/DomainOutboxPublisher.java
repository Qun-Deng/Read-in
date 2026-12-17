package com.readingagent.modules.event.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.echo.messaging.NoteCreatedEchoProducer;
import com.readingagent.modules.graph.index.KnowledgeSourceSavedEvent;
import com.readingagent.modules.note.event.NoteCreatedEvent;
import com.readingagent.modules.pipeline.config.RabbitMqNames;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DomainOutboxPublisher {
    private final DomainOutboxMapper outboxMapper;
    private final ObjectMapper objectMapper;
    private final NoteCreatedEchoProducer echoProducer;
    private final int batchSize;
    @Value("${echo.outbox.max-attempts:12}")
    private int maxAttempts=12;

    public DomainOutboxPublisher(
            DomainOutboxMapper outboxMapper,
            ObjectMapper objectMapper,
            NoteCreatedEchoProducer echoProducer,
            @Value("${echo.outbox.batch-size:20}") int batchSize) {
        this.outboxMapper = outboxMapper;
        this.objectMapper = objectMapper;
        this.echoProducer = echoProducer;
        this.batchSize = batchSize;
    }

    // Claim and finish are separate atomic statements. Never hold a DB connection waiting for broker ACK.
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public void publishPending() {
        for (int i=0;i<batchSize;i++) {
            var event=outboxMapper.claimNext();
            if (event==null) break;
            try {
                dispatch(event);
            } catch (Exception exception) {
                int attempts = event.getAttempts() + 1;
                outboxMapper.markFailed(
                        event.getId(),event.getClaimId(),maxAttempts,
                        errorMessage(exception),
                        OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(Math.min(60, attempts * 5L)));
                continue;
            }
            outboxMapper.markPublished(event.getId(),event.getClaimId(),OffsetDateTime.now(ZoneOffset.UTC));
        }
    }

    private void dispatch(DomainOutboxEvent event) throws Exception {
        switch (event.getEventType()) {
            case NoteCreatedEvent.EVENT_TYPE ->
                    echoProducer.publish(objectMapper.readValue(event.getPayload(), NoteCreatedEvent.class));
            case KnowledgeSourceSavedEvent.EVENT_TYPE -> echoProducer.publish(
                    RabbitMqNames.KNOWLEDGE_ROUTING_KEY,
                    event.getEventKey(),
                    objectMapper.readValue(event.getPayload(), KnowledgeSourceSavedEvent.class));
            default -> throw new IllegalArgumentException("Unsupported domain event type");
        }
    }

    private String errorMessage(Exception exception) {
        String message = exception.getClass().getSimpleName();
        if (exception.getMessage() != null && !exception.getMessage().isBlank()) {
            message += ": " + exception.getMessage();
        }
        return message.length() <= 500 ? message : message.substring(0, 500);
    }
}
