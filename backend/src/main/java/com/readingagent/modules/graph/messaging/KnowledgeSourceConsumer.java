package com.readingagent.modules.graph.messaging;

import com.readingagent.modules.graph.index.KnowledgeSourceSavedEvent;
import com.readingagent.modules.pipeline.config.RabbitMqNames;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "echo.worker.enabled", havingValue = "true", matchIfMissing = true)
public class KnowledgeSourceConsumer {
    private final KnowledgeSourceHandler handler;

    public KnowledgeSourceConsumer(KnowledgeSourceHandler handler) {
        this.handler = handler;
    }

    @RabbitListener(queues = RabbitMqNames.KNOWLEDGE_QUEUE)
    public void consume(KnowledgeSourceSavedEvent event) {
        handler.handle(event);
    }
}
