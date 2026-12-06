package com.readingagent.modules.event.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.echo.messaging.NoteCreatedEchoProducer;
import com.readingagent.modules.note.event.NoteCreatedEvent;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DomainOutboxPublisher {
    private final DomainOutboxMapper outboxMapper;
    private final ObjectMapper objectMapper;
    private final NoteCreatedEchoProducer echoProducer;
    private final int batchSize;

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

    @Transactional
    public void publishPending() {
        List<DomainOutboxEvent> events = outboxMapper.findPendingDue(batchSize);
        for (DomainOutboxEvent event : events) {
            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
            try {
                NoteCreatedEvent payload = noteCreatedPayload(event);
                echoProducer.publish(payload);
                outboxMapper.markPublished(event.getId(), now);
            } catch (Exception exception) {
                int attempts = event.getAttempts() + 1;
                outboxMapper.markFailed(
                        event.getId(),
                        errorMessage(exception),
                        now.plusSeconds(Math.min(60, attempts * 5L)));
            }
        }
    }

    private NoteCreatedEvent noteCreatedPayload(DomainOutboxEvent event) throws Exception {
        if (!NoteCreatedEvent.EVENT_TYPE.equals(event.getEventType())) {
            throw new IllegalArgumentException("Unsupported domain event type");
        }
        return objectMapper.readValue(event.getPayload(), NoteCreatedEvent.class);
    }

    private String errorMessage(Exception exception) {
        String message = exception.getClass().getSimpleName();
        if (exception.getMessage() != null && !exception.getMessage().isBlank()) {
            message += ": " + exception.getMessage();
        }
        return message.length() <= 500 ? message : message.substring(0, 500);
    }
}
