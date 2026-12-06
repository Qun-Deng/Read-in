package com.readingagent.modules.echo.messaging;

import com.readingagent.modules.note.event.NoteCreatedEvent;
import com.readingagent.modules.pipeline.config.RabbitMqNames;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "echo.worker.enabled", havingValue = "true", matchIfMissing = true)
public class NoteCreatedEchoConsumer {
    private final NoteCreatedEchoHandler handler;

    public NoteCreatedEchoConsumer(NoteCreatedEchoHandler handler) {
        this.handler = handler;
    }

    @RabbitListener(queues = RabbitMqNames.ECHO_QUEUE)
    public void consume(NoteCreatedEvent event) {
        handler.handle(event);
    }
}
