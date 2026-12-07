package com.readingagent.modules.pipeline.config;

public final class RabbitMqNames {
    public static final String PARSE_EXCHANGE = "book.parse.exchange";
    public static final String PARSE_QUEUE = "book.parse.queue";
    public static final String PARSE_ROUTING_KEY = "book.parse.routing";
    public static final String DEAD_LETTER_EXCHANGE = "book.parse.dlx";
    public static final String DEAD_LETTER_QUEUE = "book.parse.dlq";
    public static final String DEAD_LETTER_ROUTING_KEY = "book.parse.dead";
    public static final String ECHO_EXCHANGE = "echo.events.exchange";
    public static final String ECHO_QUEUE = "echo.note.created.queue";
    public static final String ECHO_ROUTING_KEY = "echo.note.created";
    public static final String ECHO_DEAD_LETTER_EXCHANGE = "echo.events.dlx";
    public static final String ECHO_DEAD_LETTER_QUEUE = "echo.note.created.dlq";
    public static final String ECHO_DEAD_LETTER_ROUTING_KEY = "echo.note.created.dead";
    public static final String KNOWLEDGE_QUEUE = "knowledge.source.saved.queue";
    public static final String KNOWLEDGE_ROUTING_KEY = "knowledge.source.saved";
    public static final String KNOWLEDGE_DEAD_LETTER_QUEUE = "knowledge.source.saved.dlq";
    public static final String KNOWLEDGE_DEAD_LETTER_ROUTING_KEY = "knowledge.source.saved.dead";

    private RabbitMqNames() {
    }
}
