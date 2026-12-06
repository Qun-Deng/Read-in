package com.readingagent.modules.echo.messaging;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.event.consumption.DomainEventConsumptionMapper;
import com.readingagent.modules.echo.service.CrossBookEchoService;
import com.readingagent.modules.note.event.NoteCreatedEvent;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NoteCreatedEchoHandler {
    static final String CONSUMER_NAME = "echo-note-created";

    private final DomainEventConsumptionMapper consumptionMapper;
    private final CrossBookEchoService echoService;

    public NoteCreatedEchoHandler(
            DomainEventConsumptionMapper consumptionMapper,
            CrossBookEchoService echoService) {
        this.consumptionMapper = consumptionMapper;
        this.echoService = echoService;
    }

    @Transactional
    public void handle(NoteCreatedEvent event) {
        if (consumptionMapper.claim(CONSUMER_NAME, event.eventKey()) == 0) {
            return;
        }
        try {
            UserContext.setUserId(event.userId());
            echoService.evaluateForNote(event.noteId());
        } catch (BusinessException exception) {
            if (exception.getCode() != 404) {
                throw exception;
            }
        } finally {
            UserContext.clear();
        }
    }
}
