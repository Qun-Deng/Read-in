package com.readingagent.modules.pipeline.messaging;

import com.readingagent.modules.pipeline.config.RabbitMqNames;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class BookParseProducer {
    private final RabbitTemplate rabbitTemplate;
    private final boolean enabled;

    public BookParseProducer(RabbitTemplate rabbitTemplate,
                             @Value("${pipeline.messaging.enabled}") boolean enabled) {
        this.rabbitTemplate = rabbitTemplate;
        this.enabled = enabled;
    }

    public void publish(BookParseMessage message) {
        if (!enabled) {
            return;
        }
        rabbitTemplate.convertAndSend(
                RabbitMqNames.PARSE_EXCHANGE,
                RabbitMqNames.PARSE_ROUTING_KEY,
                message);
    }
}
