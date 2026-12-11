package com.readingagent.modules.ai.routing;

import com.readingagent.modules.ai.crypto.ApiKeyEncryptor;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class UserAiModelRouter {
    private final JdbcTemplate jdbc;
    private final ApiKeyEncryptor encryptor;
    private final ObjectProvider<OpenAiChatModel> system;
    private final String baseUrl;
    private final ToolCallingManager toolCallingManager;
    private final ObservationRegistry observationRegistry;

    public UserAiModelRouter(JdbcTemplate jdbc, ApiKeyEncryptor encryptor, ObjectProvider<OpenAiChatModel> system,
                             @Value("${ai.deepseek.base-url:https://api.deepseek.com}") String baseUrl) {
        this(jdbc, encryptor, system, baseUrl, null, null);
    }

    @Autowired
    public UserAiModelRouter(
            JdbcTemplate jdbc,
            ApiKeyEncryptor encryptor,
            ObjectProvider<OpenAiChatModel> system,
            @Value("${ai.deepseek.base-url:https://api.deepseek.com}") String baseUrl,
            ObjectProvider<ToolCallingManager> toolCallingManager,
            ObjectProvider<ObservationRegistry> observationRegistry) {
        this.jdbc = jdbc;
        this.encryptor = encryptor;
        this.system = system;
        this.baseUrl = baseUrl;
        this.toolCallingManager = toolCallingManager == null ? null : toolCallingManager.getIfAvailable();
        this.observationRegistry = observationRegistry == null ? null : observationRegistry.getIfAvailable();
    }

    public ChatModel resolveChatModel(Long userId) {
        if (userId == null) return system.getIfAvailable();
        // No credential cache: a rotation or removal applies to the next request.
        return jdbc.query("SELECT chat_model, encrypted_key FROM user_ai_configs WHERE user_id = ?",
                (rs, i) -> buildUserOpenAiModel(rs.getString("chat_model"), encryptor.decrypt(rs.getString("encrypted_key"))),
                userId).stream().findFirst().orElseGet(system::getIfAvailable);
    }

    OpenAiChatModel buildUserOpenAiModel(String chatModel, String apiKey) {
        var api = OpenAiApi.builder()
                .baseUrl(baseUrl)
                .completionsPath("/chat/completions")
                .apiKey(apiKey)
                .build();
        var builder = OpenAiChatModel.builder()
                .openAiApi(api)
                .defaultOptions(OpenAiChatOptions.builder().model(chatModel).build());
        if (toolCallingManager != null) {
            builder.toolCallingManager(toolCallingManager);
        }
        if (observationRegistry != null) {
            builder.observationRegistry(observationRegistry);
        }
        return builder.build();
    }
}
