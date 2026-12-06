package com.readingagent.modules.chat.generation;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.rag.context.ContextPacket;
import java.util.Optional;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

@Component
public class SpringAiStreamingAnswerGenerator implements StreamingAnswerGenerator {
    private final ChatClient chatClient;

    public SpringAiStreamingAnswerGenerator(Optional<ChatClient.Builder> chatClientBuilder) {
        this.chatClient = chatClientBuilder.map(ChatClient.Builder::build).orElse(null);
    }

    @Override
    public Flux<String> stream(ContextPacket packet) {
        return Flux.defer(() -> {
            if (chatClient == null) {
                return Flux.error(new BusinessException(503, "Language model is not configured"));
            }
            return chatClient.prompt()
                    .system(packet.systemPrompt())
                    .user(packet.userPrompt())
                    .stream()
                    .content();
        }).filter(token -> token != null && !token.isEmpty())
                .switchIfEmpty(Flux.error(new BusinessException(
                        502, "Language model returned an empty answer")))
                .onErrorMap(exception -> exception instanceof BusinessException
                        ? exception
                        : new BusinessException(502, "Language model request failed"));
    }
}
