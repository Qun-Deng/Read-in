package com.readingagent.modules.chat.generation;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.rag.context.ContextPacket;
import java.util.Optional;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Component;

@Component
public class SpringAiAnswerGenerator implements AnswerGenerator {
    private final ChatClient chatClient;

    public SpringAiAnswerGenerator(Optional<ChatClient.Builder> chatClientBuilder) {
        this.chatClient = chatClientBuilder.map(ChatClient.Builder::build).orElse(null);
    }

    @Override
    public String generate(ContextPacket packet) {
        if (chatClient == null) {
            throw new BusinessException(503, "Language model is not configured");
        }
        try {
            String content = chatClient.prompt()
                    .system(packet.systemPrompt())
                    .user(packet.userPrompt())
                    .call()
                    .content();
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
