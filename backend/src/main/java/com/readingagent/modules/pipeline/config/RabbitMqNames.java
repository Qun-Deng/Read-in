package com.readingagent.modules.pipeline.config;

public final class RabbitMqNames {
    public static final String PARSE_EXCHANGE = "book.parse.exchange";
    public static final String PARSE_QUEUE = "book.parse.queue";
    public static final String PARSE_ROUTING_KEY = "book.parse.routing";
    public static final String DEAD_LETTER_EXCHANGE = "book.parse.dlx";
    public static final String DEAD_LETTER_QUEUE = "book.parse.dlq";
    public static final String DEAD_LETTER_ROUTING_KEY = "book.parse.dead";

    private RabbitMqNames() {
    }
}
