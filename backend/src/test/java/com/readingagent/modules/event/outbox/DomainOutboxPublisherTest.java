package com.readingagent.modules.event.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.echo.messaging.NoteCreatedEchoProducer;
import com.readingagent.modules.note.event.NoteCreatedEvent;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DomainOutboxPublisherTest {
    private final DomainOutboxMapper outboxMapper = mock(DomainOutboxMapper.class);
    private final NoteCreatedEchoProducer producer = mock(NoteCreatedEchoProducer.class);
    private final DomainOutboxPublisher publisher = new DomainOutboxPublisher(
            outboxMapper, new ObjectMapper(), producer, 20);

    @Test
    void publishesPendingNoteEventAndMarksItPublished() throws Exception {
        DomainOutboxEvent event = event(1L, 0);
        when(outboxMapper.claimNext()).thenReturn(event).thenReturn(null);

        publisher.publishPending();

        verify(producer).publish(new NoteCreatedEvent("note-created:42", 42L, 7L));
        verify(outboxMapper).markPublished(eq(1L),eq(event.getClaimId()),any(OffsetDateTime.class));
        verify(outboxMapper, never()).markFailed(any(),any(),eq(12),any(),any());
    }

    @Test
    void keepsEventPendingWithBackoffWhenPublishingFails() throws Exception {
        DomainOutboxEvent event = event(1L, 2);
        when(outboxMapper.claimNext()).thenReturn(event).thenReturn(null);
        doThrow(new IllegalStateException("broker unavailable"))
                .when(producer).publish(any(NoteCreatedEvent.class));
        OffsetDateTime before = OffsetDateTime.now().minusSeconds(1);

        publisher.publishPending();

        ArgumentCaptor<OffsetDateTime> retryAt = ArgumentCaptor.forClass(OffsetDateTime.class);
        verify(outboxMapper).markFailed(eq(1L),eq(event.getClaimId()),eq(12),
                org.mockito.ArgumentMatchers.contains("broker unavailable"),
                retryAt.capture());
        assertThat(retryAt.getValue()).isAfter(before.plusSeconds(15));
        verify(outboxMapper, never()).markPublished(any(),any(),any());
    }

    @Test
    void routesKnowledgeSourceEventsToTheKnowledgeQueue() throws Exception {
        DomainOutboxEvent event = new DomainOutboxEvent();
        event.setId(2L);
        event.setEventKey("knowledge-source:note:42:x");
        event.setEventType(com.readingagent.modules.graph.index.KnowledgeSourceSavedEvent.EVENT_TYPE);
        event.setPayload("""
                {"eventKey":"knowledge-source:note:42:x","sourceType":"NOTE","refId":42,"userId":7}
                """);
        event.setAttempts(0);
        when(outboxMapper.claimNext()).thenReturn(event).thenReturn(null);

        publisher.publishPending();

        verify(producer).publish(
                com.readingagent.modules.pipeline.config.RabbitMqNames.KNOWLEDGE_ROUTING_KEY,
                "knowledge-source:note:42:x",
                new com.readingagent.modules.graph.index.KnowledgeSourceSavedEvent(
                        "knowledge-source:note:42:x",
                        com.readingagent.modules.graph.index.KnowledgeSourceType.NOTE, 42L, 7L));
        verify(outboxMapper).markPublished(eq(2L),eq(event.getClaimId()),any(OffsetDateTime.class));
    }

    @Test
    void failsUnknownEventTypesWithoutPublishing() throws Exception {
        DomainOutboxEvent event = event(3L, 0);
        event.setEventType("SOMETHING_ELSE");
        when(outboxMapper.claimNext()).thenReturn(event).thenReturn(null);

        publisher.publishPending();

        verify(outboxMapper).markFailed(eq(3L),eq(event.getClaimId()),eq(12), org.mockito.ArgumentMatchers.contains("Unsupported"), any());
        verify(producer, never()).publish(any(NoteCreatedEvent.class));
    }

    private DomainOutboxEvent event(Long id, int attempts) throws Exception {
        DomainOutboxEvent event = new DomainOutboxEvent();
        event.setId(id);
        event.setEventKey("note-created:42");
        event.setEventType(NoteCreatedEvent.EVENT_TYPE);
        event.setPayload(new ObjectMapper().writeValueAsString(
                new NoteCreatedEvent("note-created:42", 42L, 7L)));
        event.setAttempts(attempts);
        return event;
    }
}
