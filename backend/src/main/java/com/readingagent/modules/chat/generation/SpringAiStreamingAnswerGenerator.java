package com.readingagent.modules.chat.generation;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.rag.context.ContextPacket;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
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
            // content() discards finish metadata. A length stop may carry the last visible delta.
            var truncated = new AtomicBoolean();
            return chatClient.prompt()
                    .system(packet.systemPrompt())
                    .user(packet.userPrompt())
                    .stream()
                    .chatResponse()
                    .mapNotNull(response -> {
                        var result = response.getResult();
                        if (result == null) return null;
                        String reason = result.getMetadata() == null ? null : result.getMetadata().getFinishReason();
                        if (reason != null) {
                            switch (reason.strip().toLowerCase(Locale.ROOT)) {
                                case "length", "max_tokens", "max_output_tokens" -> truncated.set(true);
                                case "content_filter", "safety" ->
                                        throw new BusinessException(422, "Language model could not finish the answer");
                            }
                        }
                        return result.getOutput() == null ? null : result.getOutput().getText();
                    })
                    .concatWith(Flux.defer(() -> truncated.get()
                            ? Flux.error(new BusinessException(422, "Answer reached the length limit and was not saved"))
                            : Flux.empty()));
        }).filter(token -> !token.isEmpty())
                .switchIfEmpty(Flux.error(new BusinessException(
                        502, "Language model returned an empty answer")))
                .onErrorMap(exception -> exception instanceof BusinessException
                        ? exception
                        : new BusinessException(502, "Language model request failed"));
    }
}
