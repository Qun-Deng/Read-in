package com.readingagent.modules.echo.service;

import com.readingagent.modules.graph.GraphWork;

/** Judges how a new note relates to the reader's other notes and passages, for the knowledge graph. */
public interface CrossBookEchoService {

    /** @return how many new knowledge links were added. */
    int evaluateForNote(Long sourceNoteId);

    GraphWork.Prepared<Integer> prepare(Long sourceNoteId);
}
