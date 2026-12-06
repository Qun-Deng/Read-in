package com.readingagent.modules.note.event;

import com.readingagent.modules.event.outbox.DomainOutboxWriter;
import org.springframework.stereotype.Service;

@Service
public class NoteEventOutbox {
    private final DomainOutboxWriter outboxWriter;

    public NoteEventOutbox(DomainOutboxWriter outboxWriter) {
        this.outboxWriter = outboxWriter;
    }

    public void noteCreated(Long noteId, Long userId) {
        NoteCreatedEvent event = NoteCreatedEvent.of(noteId, userId);
        outboxWriter.enqueue(event.eventKey(), NoteCreatedEvent.EVENT_TYPE, event);
    }
}
