package com.readingagent.modules.echo.service;

/** Judges how a new note relates to the reader's other notes and passages, for the knowledge graph. */
public interface CrossBookEchoService {

    /** @return how many new knowledge links were added. */
    int evaluateForNote(Long sourceNoteId);
}
