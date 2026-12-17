package com.readingagent.modules.echo.messaging;

import com.readingagent.modules.note.event.NoteCreatedEvent;
import com.readingagent.modules.pipeline.config.RabbitMqNames;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class NoteCreatedEchoProducerTest {
    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
    private final NoteCreatedEvent event =
            new NoteCreatedEvent("note-created:42", 42L, 7L);

    @Test
    void waitsForBrokerAcknowledgementBeforeReturning() {
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(3);
            correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(rabbitTemplate).convertAndSend(
                eq(RabbitMqNames.ECHO_EXCHANGE),
                eq(RabbitMqNames.ECHO_ROUTING_KEY),
                eq(event),
                any(CorrelationData.class));
        NoteCreatedEchoProducer producer = new NoteCreatedEchoProducer(rabbitTemplate, 1000);

        producer.publish(event);

        verify(rabbitTemplate).convertAndSend(
                eq(RabbitMqNames.ECHO_EXCHANGE),
                eq(RabbitMqNames.ECHO_ROUTING_KEY),
                eq(event),
                any(CorrelationData.class));
    }

    @Test
    void aReturnedMessageIsNotPublishedEvenWhenExchangeAcknowledgesIt() {
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(3);
            correlation.setReturned(new org.springframework.amqp.core.ReturnedMessage(
                    new org.springframework.amqp.core.Message(new byte[0]),312,"NO_ROUTE","exchange","missing"));
            correlation.getFuture().complete(new CorrelationData.Confirm(true,null));
            return null;
        }).when(rabbitTemplate).convertAndSend(eq(RabbitMqNames.ECHO_EXCHANGE),
                eq(RabbitMqNames.ECHO_ROUTING_KEY),eq(event),any(CorrelationData.class));
        assertThatThrownBy(()->new NoteCreatedEchoProducer(rabbitTemplate,1000).publish(event))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("unroutable");
    }

    @Test
    void rejectsBrokerNack() {
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(3);
            correlation.getFuture().complete(new CorrelationData.Confirm(false, "nack"));
            return null;
        }).when(rabbitTemplate).convertAndSend(
                eq(RabbitMqNames.ECHO_EXCHANGE),
                eq(RabbitMqNames.ECHO_ROUTING_KEY),
                eq(event),
                any(CorrelationData.class));
        NoteCreatedEchoProducer producer = new NoteCreatedEchoProducer(rabbitTemplate, 1000);

        assertThatThrownBy(() -> producer.publish(event))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not acknowledged");
    }

    @Test
    void rejectsMissingConfirmation() {
        NoteCreatedEchoProducer producer = new NoteCreatedEchoProducer(rabbitTemplate, 20);

        assertThatThrownBy(() -> producer.publish(event))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("confirmation failed");
    }
}
