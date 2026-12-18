package com.readingagent.modules.echo.messaging;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.graph.GraphWork;
import java.util.function.Supplier;
import com.readingagent.modules.echo.service.CrossBookEchoService;
import com.readingagent.modules.note.event.NoteCreatedEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

class NoteCreatedEchoHandlerTest {
    private final GraphWork work = mock(GraphWork.class);
    private final CrossBookEchoService echoService = mock(CrossBookEchoService.class);
    private final NoteCreatedEchoHandler handler =
            new NoteCreatedEchoHandler(work, echoService);

    private void deliverOnce(NoteCreatedEvent event) {
        doAnswer(call -> call.<Supplier<GraphWork.Prepared<?>>>getArgument(2).get().write())
                .doNothing().when(work).consume(eq(NoteCreatedEchoHandler.CONSUMER_NAME), eq(event.eventKey()), any());
    }

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Test
    void handlesEachInternalEventOnceAndClearsUserContext() {
        NoteCreatedEvent event = new NoteCreatedEvent("note-created:42", 42L, 7L);
        deliverOnce(event);
        doAnswer(invocation -> {
            assertThat(UserContext.getUserId()).isEqualTo(7L);
            return (GraphWork.Prepared<Integer>) () -> 0;
        }).when(echoService).prepare(42L);

        handler.handle(event);
        handler.handle(event);

        verify(echoService, times(1)).prepare(42L);
        assertThat(UserContext.getUserId()).isNull();
    }

    @Test
    void propagatesTransientFailureForRabbitRetryAndClearsUserContext() {
        NoteCreatedEvent event = new NoteCreatedEvent("note-created:43", 43L, 8L);
        deliverOnce(event);
        doThrow(new IllegalStateException("model timeout"))
                .when(echoService).prepare(43L);

        assertThatThrownBy(() -> handler.handle(event))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("model timeout");
        assertThat(UserContext.getUserId()).isNull();
    }
}
