package com.readingagent.modules.chat.config;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ChatStreamConfig {

    @Bean(name = "chatStreamExecutor", destroyMethod = "close")
    ThreadPoolExecutor chatStreamExecutor(
            @Value("${chat.stream.concurrency:16}") int concurrency,
            @Value("${chat.stream.queue-capacity:48}") int queueCapacity) {
        return new ThreadPoolExecutor(concurrency, concurrency, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity), Thread.ofVirtual().name("chat-delivery-", 0).factory(),
                new ThreadPoolExecutor.AbortPolicy());
    }

    // One worker owns a turn through delivery. Waiting requests have no session, lease or model budget.
    @Bean(name = "readingAgentStreamExecutor", destroyMethod = "close")
    ThreadPoolExecutor readingAgentStreamExecutor(
            @Value("${readingagent.stream.concurrency:64}") int concurrency,
            @Value("${readingagent.stream.queue-capacity:192}") int queueCapacity) {
        return new ThreadPoolExecutor(concurrency, concurrency, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCapacity), Thread.ofVirtual().name("agent-delivery-", 0).factory(),
                new ThreadPoolExecutor.AbortPolicy());
    }
}
