package com.readingagent.modules.pipeline.messaging;

import com.readingagent.modules.pipeline.config.RabbitMqNames;
import com.readingagent.modules.pipeline.service.PipelineProcessor;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "pipeline.worker.enabled", havingValue = "true", matchIfMissing = true)
public class BookParseConsumer {
    private final PipelineProcessor processor;

    public BookParseConsumer(PipelineProcessor processor) {
        this.processor = processor;
    }

    @RabbitListener(queues = RabbitMqNames.PARSE_QUEUE)
    public void consume(BookParseMessage message) {
        processor.process(message);
    }
}
