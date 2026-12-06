package com.readingagent.modules.event.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

@Service
public class DomainOutboxWriter {
    private final DomainOutboxMapper outboxMapper;
    private final ObjectMapper objectMapper;

    public DomainOutboxWriter(DomainOutboxMapper outboxMapper, ObjectMapper objectMapper) {
        this.outboxMapper = outboxMapper;
        this.objectMapper = objectMapper;
    }

    public void enqueue(String eventKey, String eventType, Object payload) {
        try {
            outboxMapper.insert(
                    eventKey,
                    eventType,
                    objectMapper.writeValueAsString(payload));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize domain event", exception);
        }
    }
}
