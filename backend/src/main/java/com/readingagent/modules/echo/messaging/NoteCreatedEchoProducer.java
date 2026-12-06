package com.readingagent.modules.echo.messaging;

import com.readingagent.modules.note.event.NoteCreatedEvent;
import com.readingagent.modules.pipeline.config.RabbitMqNames;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Service;

@Service
public class NoteCreatedEchoProducer {
    private final RabbitTemplate rabbitTemplate;

    public NoteCreatedEchoProducer(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    public void publish(NoteCreatedEvent event) {
        rabbitTemplate.convertAndSend(
                RabbitMqNames.ECHO_EXCHANGE,
                RabbitMqNames.ECHO_ROUTING_KEY,
                event);
    }
}
