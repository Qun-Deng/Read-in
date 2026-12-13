package com.readingagent.modules.ai.routing;

import com.readingagent.modules.ai.gateway.AiGatewayService;
import com.readingagent.modules.ai.gateway.AiRoutePlan.ModelEndpoint;
import com.readingagent.modules.ai.resilience.LlmResilienceGuard;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

/**
 * Primary {@link ChatModel} bean delegating all Spring AI {@code ChatModel} and {@code ChatClient}
 * calls through {@link AiGatewayService}, preserving Spring AI 1.1 tool-calling options,
 * per-user BYOK isolation, task/phase routing, budget enforcement, usage tracking, and circuit breaking.
 */
public class UserScopedChatModel implements ChatModel {
    private final AiGatewayService gateway;

    public UserScopedChatModel(UserAiModelRouter router) {
        this(router, null);
    }

    public UserScopedChatModel(UserAiModelRouter router, LlmResilienceGuard resilienceGuard) {
        this(new AiGatewayService(router, resilienceGuard));
    }

    public UserScopedChatModel(AiGatewayService gateway) {
        this.gateway = gateway;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        return gateway.call(prompt);
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return gateway.stream(prompt);
    }

    @Override
    public ChatOptions getDefaultOptions() {
        // ChatClient snapshots defaults at construction, before a reader is authenticated.
        // Let the selected delegate apply its own defaults at call time.
        return null;
    }

    static Prompt adaptPromptForDelegate(ChatModel target, Prompt prompt) {
        ModelEndpoint endpoint = new ModelEndpoint(
                UserAiModelRouter.SYSTEM_PROVIDER,
                UserAiModelRouter.extractDefaultModelName(target),
                target,
                false,
                false);
        return AiGatewayService.adaptPromptForEndpoint(endpoint, prompt, false, false);
    }
}
