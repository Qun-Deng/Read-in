package com.readingagent.modules.echo.messaging;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.echo.tool.SourceNoteTool;
import com.readingagent.modules.graph.GraphWork;
import com.readingagent.modules.echo.service.CrossBookEchoService;
import com.readingagent.modules.note.event.NoteCreatedEvent;
import org.springframework.stereotype.Service;

@Service
public class NoteCreatedEchoHandler {
    static final String CONSUMER_NAME = "echo-note-created";

    private final GraphWork work;
    private final CrossBookEchoService echoService;

    public NoteCreatedEchoHandler(
            GraphWork work,
            CrossBookEchoService echoService) {
        this.work = work;
        this.echoService = echoService;
    }

    public void handle(NoteCreatedEvent event) {
        UserContext.runAs(event.userId(), () -> work.consume(CONSUMER_NAME, event.eventKey(), () -> {
            try {
                return echoService.prepare(event.noteId());
            } catch (SourceNoteTool.MissingSource missing) {
                return () -> 0;
            }
        }));
    }
}
