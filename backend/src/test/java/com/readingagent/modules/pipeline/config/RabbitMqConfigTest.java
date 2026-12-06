package com.readingagent.modules.pipeline.config;

import com.readingagent.modules.pipeline.messaging.BookParseMessage;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;

import static org.assertj.core.api.Assertions.assertThat;

class RabbitMqConfigTest {
    private final RabbitMqConfig config = new RabbitMqConfig();

    @Test
    void declaresDurablePipelineAndDeadLetterTopology() {
        DirectExchange exchange = config.parseExchange();
        Queue queue = config.parseQueue();
        Queue deadLetterQueue = config.deadLetterQueue();
        Queue echoQueue = config.echoQueue();
        Queue echoDeadLetterQueue = config.echoDeadLetterQueue();

        assertThat(exchange.getName()).isEqualTo(RabbitMqNames.PARSE_EXCHANGE);
        assertThat(exchange.isDurable()).isTrue();
        assertThat(queue.getName()).isEqualTo(RabbitMqNames.PARSE_QUEUE);
        assertThat(queue.isDurable()).isTrue();
        assertThat(queue.getArguments())
                .containsEntry("x-dead-letter-exchange", RabbitMqNames.DEAD_LETTER_EXCHANGE)
                .containsEntry("x-dead-letter-routing-key", RabbitMqNames.DEAD_LETTER_ROUTING_KEY);
        assertThat(deadLetterQueue.getName()).isEqualTo(RabbitMqNames.DEAD_LETTER_QUEUE);
        assertThat(deadLetterQueue.isDurable()).isTrue();
        assertThat(echoQueue.getName()).isEqualTo(RabbitMqNames.ECHO_QUEUE);
        assertThat(echoQueue.isDurable()).isTrue();
        assertThat(echoQueue.getArguments())
                .containsEntry("x-dead-letter-exchange", RabbitMqNames.ECHO_DEAD_LETTER_EXCHANGE)
                .containsEntry("x-dead-letter-routing-key", RabbitMqNames.ECHO_DEAD_LETTER_ROUTING_KEY);
        assertThat(echoDeadLetterQueue.getName()).isEqualTo(RabbitMqNames.ECHO_DEAD_LETTER_QUEUE);
        assertThat(echoDeadLetterQueue.isDurable()).isTrue();
    }

    @Test
    void messageCarriesOnlyInternalJobIdentity() {
        BookParseMessage message = new BookParseMessage(10L, 20L, 30L);

        assertThat(message).isEqualTo(new BookParseMessage(10L, 20L, 30L));
    }
}
