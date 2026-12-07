package com.readingagent.modules.pipeline.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMqConfig {

    @Bean
    public RabbitAdmin rabbitAdmin(ConnectionFactory connectionFactory) {
        return new RabbitAdmin(connectionFactory);
    }

    @Bean
    public DirectExchange parseExchange() {
        return new DirectExchange(RabbitMqNames.PARSE_EXCHANGE, true, false);
    }

    @Bean
    public Queue parseQueue() {
        return QueueBuilder.durable(RabbitMqNames.PARSE_QUEUE)
                .deadLetterExchange(RabbitMqNames.DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(RabbitMqNames.DEAD_LETTER_ROUTING_KEY)
                .build();
    }

    @Bean
    public Binding parseBinding(Queue parseQueue, DirectExchange parseExchange) {
        return BindingBuilder.bind(parseQueue).to(parseExchange).with(RabbitMqNames.PARSE_ROUTING_KEY);
    }

    @Bean
    public DirectExchange deadLetterExchange() {
        return new DirectExchange(RabbitMqNames.DEAD_LETTER_EXCHANGE, true, false);
    }

    @Bean
    public Queue deadLetterQueue() {
        return QueueBuilder.durable(RabbitMqNames.DEAD_LETTER_QUEUE).build();
    }

    @Bean
    public Binding deadLetterBinding(Queue deadLetterQueue, DirectExchange deadLetterExchange) {
        return BindingBuilder.bind(deadLetterQueue).to(deadLetterExchange)
                .with(RabbitMqNames.DEAD_LETTER_ROUTING_KEY);
    }

    @Bean
    public DirectExchange echoExchange() {
        return new DirectExchange(RabbitMqNames.ECHO_EXCHANGE, true, false);
    }

    @Bean
    public Queue echoQueue() {
        return QueueBuilder.durable(RabbitMqNames.ECHO_QUEUE)
                .deadLetterExchange(RabbitMqNames.ECHO_DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(RabbitMqNames.ECHO_DEAD_LETTER_ROUTING_KEY)
                .build();
    }

    @Bean
    public Binding echoBinding(Queue echoQueue, DirectExchange echoExchange) {
        return BindingBuilder.bind(echoQueue).to(echoExchange).with(RabbitMqNames.ECHO_ROUTING_KEY);
    }

    @Bean
    public DirectExchange echoDeadLetterExchange() {
        return new DirectExchange(RabbitMqNames.ECHO_DEAD_LETTER_EXCHANGE, true, false);
    }

    @Bean
    public Queue echoDeadLetterQueue() {
        return QueueBuilder.durable(RabbitMqNames.ECHO_DEAD_LETTER_QUEUE).build();
    }

    @Bean
    public Binding echoDeadLetterBinding(
            Queue echoDeadLetterQueue,
            DirectExchange echoDeadLetterExchange) {
        return BindingBuilder.bind(echoDeadLetterQueue)
                .to(echoDeadLetterExchange)
                .with(RabbitMqNames.ECHO_DEAD_LETTER_ROUTING_KEY);
    }

    @Bean
    public Queue knowledgeQueue() {
        return QueueBuilder.durable(RabbitMqNames.KNOWLEDGE_QUEUE)
                .deadLetterExchange(RabbitMqNames.ECHO_DEAD_LETTER_EXCHANGE)
                .deadLetterRoutingKey(RabbitMqNames.KNOWLEDGE_DEAD_LETTER_ROUTING_KEY)
                .build();
    }

    @Bean
    public Binding knowledgeBinding(Queue knowledgeQueue, DirectExchange echoExchange) {
        return BindingBuilder.bind(knowledgeQueue).to(echoExchange).with(RabbitMqNames.KNOWLEDGE_ROUTING_KEY);
    }

    @Bean
    public Queue knowledgeDeadLetterQueue() {
        return QueueBuilder.durable(RabbitMqNames.KNOWLEDGE_DEAD_LETTER_QUEUE).build();
    }

    @Bean
    public Binding knowledgeDeadLetterBinding(Queue knowledgeDeadLetterQueue, DirectExchange echoDeadLetterExchange) {
        return BindingBuilder.bind(knowledgeDeadLetterQueue)
                .to(echoDeadLetterExchange)
                .with(RabbitMqNames.KNOWLEDGE_DEAD_LETTER_ROUTING_KEY);
    }

    @Bean
    public MessageConverter rabbitMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }
}
