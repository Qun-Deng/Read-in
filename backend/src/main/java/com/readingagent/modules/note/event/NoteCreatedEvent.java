package com.readingagent.modules.note.event;

public record NoteCreatedEvent(String eventKey, Long noteId, Long userId) {
    public static final String EVENT_TYPE = "NOTE_CREATED";

    public static NoteCreatedEvent of(Long noteId, Long userId) {
        return new NoteCreatedEvent("note-created:" + noteId, noteId, userId);
    }
}
