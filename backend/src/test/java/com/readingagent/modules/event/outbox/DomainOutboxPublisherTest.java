package com.readingagent.modules.event.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.echo.messaging.NoteCreatedEchoProducer;
import com.readingagent.modules.note.event.NoteCreatedEvent;
import java.time.OffsetDateTime;
import java.util.List;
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
        when(outboxMapper.findPendingDue(20)).thenReturn(List.of(event));

        publisher.publishPending();

        verify(producer).publish(new NoteCreatedEvent("note-created:42", 42L, 7L));
        verify(outboxMapper).markPublished(eq(1L), any(OffsetDateTime.class));
        verify(outboxMapper, never()).markFailed(any(), any(), any());
    }

    @Test
    void keepsEventPendingWithBackoffWhenPublishingFails() throws Exception {
        DomainOutboxEvent event = event(1L, 2);
        when(outboxMapper.findPendingDue(20)).thenReturn(List.of(event));
        doThrow(new IllegalStateException("broker unavailable"))
                .when(producer).publish(any(NoteCreatedEvent.class));
        OffsetDateTime before = OffsetDateTime.now().minusSeconds(1);

        publisher.publishPending();

        ArgumentCaptor<OffsetDateTime> retryAt = ArgumentCaptor.forClass(OffsetDateTime.class);
        verify(outboxMapper).markFailed(eq(1L),
                org.mockito.ArgumentMatchers.contains("broker unavailable"),
                retryAt.capture());
        assertThat(retryAt.getValue()).isAfter(before.plusSeconds(15));
        verify(outboxMapper, never()).markPublished(any(), any());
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
