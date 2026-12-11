package com.readingagent.modules.ai.routing;

import com.readingagent.modules.ai.crypto.ApiKeyEncryptor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class UserAiModelRouter {
    private final JdbcTemplate jdbc;
    private final ApiKeyEncryptor encryptor;
    private final ObjectProvider<OpenAiChatModel> system;
    private final String baseUrl;

    public UserAiModelRouter(JdbcTemplate jdbc, ApiKeyEncryptor encryptor, ObjectProvider<OpenAiChatModel> system,
                             @Value("${ai.deepseek.base-url:https://api.deepseek.com}") String baseUrl) {
        this.jdbc = jdbc;
        this.encryptor = encryptor;
        this.system = system;
        this.baseUrl = baseUrl;
    }

    public ChatModel resolveChatModel(Long userId) {
        if (userId == null) return system.getIfAvailable();
        // No credential cache: a rotation or removal applies to the next request.
        return jdbc.query("SELECT chat_model, encrypted_key FROM user_ai_configs WHERE user_id = ?",
                (rs, i) -> {
                    var api = OpenAiApi.builder().baseUrl(baseUrl).completionsPath("/chat/completions")
                            .apiKey(encryptor.decrypt(rs.getString("encrypted_key"))).build();
                    return OpenAiChatModel.builder().openAiApi(api)
                            .defaultOptions(OpenAiChatOptions.builder().model(rs.getString("chat_model")).build())
                            .build();
                }, userId).stream().findFirst().orElseGet(system::getIfAvailable);
    }
}
