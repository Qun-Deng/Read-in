package com.readingagent.modules.echo.messaging;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.event.consumption.DomainEventConsumptionMapper;
import com.readingagent.modules.echo.service.CrossBookEchoService;
import com.readingagent.modules.note.event.NoteCreatedEvent;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NoteCreatedEchoHandlerTest {
    private final DomainEventConsumptionMapper consumptionMapper =
            mock(DomainEventConsumptionMapper.class);
    private final CrossBookEchoService echoService = mock(CrossBookEchoService.class);
    private final NoteCreatedEchoHandler handler =
            new NoteCreatedEchoHandler(consumptionMapper, echoService);

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Test
    void handlesEachInternalEventOnceAndClearsUserContext() {
        NoteCreatedEvent event = new NoteCreatedEvent("note-created:42", 42L, 7L);
        when(consumptionMapper.claim(NoteCreatedEchoHandler.CONSUMER_NAME, event.eventKey()))
                .thenReturn(1, 0);
        doAnswer(invocation -> {
            assertThat(UserContext.getUserId()).isEqualTo(7L);
            return List.of();
        }).when(echoService).evaluateForNote(42L);

        handler.handle(event);
        handler.handle(event);

        verify(echoService, times(1)).evaluateForNote(42L);
        assertThat(UserContext.getUserId()).isNull();
    }

    @Test
    void propagatesTransientFailureForRabbitRetryAndClearsUserContext() {
        NoteCreatedEvent event = new NoteCreatedEvent("note-created:43", 43L, 8L);
        when(consumptionMapper.claim(NoteCreatedEchoHandler.CONSUMER_NAME, event.eventKey()))
                .thenReturn(1);
        doThrow(new IllegalStateException("model timeout"))
                .when(echoService).evaluateForNote(43L);

        assertThatThrownBy(() -> handler.handle(event))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("model timeout");
        assertThat(UserContext.getUserId()).isNull();
    }
}
