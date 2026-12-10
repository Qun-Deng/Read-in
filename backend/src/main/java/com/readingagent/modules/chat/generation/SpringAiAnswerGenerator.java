package com.readingagent.modules.chat.generation;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.rag.context.ContextPacket;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Component
public class SpringAiAnswerGenerator implements AnswerGenerator {
    static final long DEFAULT_TIMEOUT_MS = 30000L;

    private final ChatClient chatClient;
    private final long timeoutMs;

    public SpringAiAnswerGenerator(Optional<ChatClient.Builder> chatClientBuilder) {
        this(chatClientBuilder, DEFAULT_TIMEOUT_MS);
    }

    @Autowired
    public SpringAiAnswerGenerator(
            Optional<ChatClient.Builder> chatClientBuilder,
            @Value("${chat.answer.timeout-ms:30000}") long timeoutMs) {
        this.chatClient = chatClientBuilder.map(ChatClient.Builder::build).orElse(null);
        this.timeoutMs = Math.max(100L, timeoutMs);
    }

    @Override
    public String generate(ContextPacket packet) {
        if (chatClient == null) {
            throw new BusinessException(503, "Language model is not configured");
        }
        try {
            String content = Mono.fromCallable(() -> chatClient.prompt()
                            .system(packet.systemPrompt())
                            .user(packet.userPrompt())
                            .call()
                            .content())
                    .subscribeOn(Schedulers.boundedElastic())
                    .timeout(Duration.ofMillis(timeoutMs))
                    .onErrorMap(TimeoutException.class,
                            error -> new BusinessException(504, "Language model request timed out"))
                    .onErrorMap(error -> !(error instanceof BusinessException),
                            error -> new BusinessException(502, "Language model request failed"))
                    .block();
            if (content == null || content.isBlank()) {
                throw new BusinessException(502, "Language model returned an empty answer");
            }
            return content;
        } catch (BusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new BusinessException(502, "Language model request failed");
        }
    }
}
