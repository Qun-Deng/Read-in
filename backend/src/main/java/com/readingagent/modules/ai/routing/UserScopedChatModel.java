package com.readingagent.modules.ai.routing;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.resilience.LlmResilienceGuard;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import reactor.core.publisher.Flux;

/**
 * Primary {@link ChatModel} bean that dynamically routes calls and streams to the active user's
 * DeepSeek account or the system default, while preserving Spring AI 1.1 tool-calling options
 * ({@code toolCallbacks}, {@code toolNames}, {@code toolContext}, {@code internalToolExecutionEnabled})
 * and applying Resilience4j circuit breaking.
 */
public class UserScopedChatModel implements ChatModel {
    private final UserAiModelRouter router;
    private final LlmResilienceGuard resilienceGuard;

    public UserScopedChatModel(UserAiModelRouter router) {
        this(router, null);
    }

    public UserScopedChatModel(UserAiModelRouter router, LlmResilienceGuard resilienceGuard) {
        this.router = router;
        this.resilienceGuard = resilienceGuard;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        ChatModel target = delegate();
        Prompt effective = adaptPromptForDelegate(target, prompt);
        if (resilienceGuard != null) {
            return resilienceGuard.executeLlm("chat.call", () -> target.call(effective));
        }
        return target.call(effective);
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        ChatModel target = delegate();
        Prompt effective = adaptPromptForDelegate(target, prompt);
        if (resilienceGuard != null) {
            return resilienceGuard.executeLlmStream("chat.stream", () -> target.stream(effective));
        }
        return target.stream(effective);
    }

    @Override
    public ChatOptions getDefaultOptions() {
        // ChatClient snapshots defaults at construction, before a reader is authenticated.
        // Let the selected delegate apply its own defaults at call time.
        return null;
    }

    static Prompt adaptPromptForDelegate(ChatModel target, Prompt prompt) {
        if (prompt == null || prompt.getOptions() == null) {
            return prompt;
        }
        ChatOptions incoming = prompt.getOptions();
        ChatOptions delegateDefaults = target.getDefaultOptions();
        String defaultModel = delegateDefaults == null ? null : delegateDefaults.getModel();

        if (incoming instanceof OpenAiChatOptions openAi) {
            if ((openAi.getModel() == null || openAi.getModel().isBlank())
                    && defaultModel != null && !defaultModel.isBlank()) {
                OpenAiChatOptions copy = openAi.copy();
                copy.setModel(defaultModel);
                return new Prompt(prompt.getInstructions(), copy);
            }
            return prompt;
        }

        if (target instanceof OpenAiChatModel && incoming instanceof ToolCallingChatOptions toolOpts) {
            OpenAiChatOptions.Builder builder = OpenAiChatOptions.builder();
            String effectiveModel = (toolOpts.getModel() != null && !toolOpts.getModel().isBlank())
                    ? toolOpts.getModel()
                    : defaultModel;
            if (effectiveModel != null && !effectiveModel.isBlank()) {
                builder.model(effectiveModel);
            }
            if (toolOpts.getTemperature() != null) {
                builder.temperature(toolOpts.getTemperature());
            }
            if (toolOpts.getMaxTokens() != null) {
                builder.maxTokens(toolOpts.getMaxTokens());
            }
            if (toolOpts.getTopP() != null) {
                builder.topP(toolOpts.getTopP());
            }
            if (toolOpts.getFrequencyPenalty() != null) {
                builder.frequencyPenalty(toolOpts.getFrequencyPenalty());
            }
            if (toolOpts.getPresencePenalty() != null) {
                builder.presencePenalty(toolOpts.getPresencePenalty());
            }
            if (toolOpts.getStopSequences() != null && !toolOpts.getStopSequences().isEmpty()) {
                builder.stop(List.copyOf(toolOpts.getStopSequences()));
            }
            if (toolOpts.getToolCallbacks() != null && !toolOpts.getToolCallbacks().isEmpty()) {
                builder.toolCallbacks(List.copyOf(toolOpts.getToolCallbacks()));
            }
            if (toolOpts.getToolNames() != null && !toolOpts.getToolNames().isEmpty()) {
                builder.toolNames(Set.copyOf(toolOpts.getToolNames()));
            }
            if (toolOpts.getToolContext() != null && !toolOpts.getToolContext().isEmpty()) {
                builder.toolContext(new LinkedHashMap<>(toolOpts.getToolContext()));
            }
            if (toolOpts.getInternalToolExecutionEnabled() != null) {
                builder.internalToolExecutionEnabled(toolOpts.getInternalToolExecutionEnabled());
            }
            return new Prompt(prompt.getInstructions(), builder.build());
        }

        return prompt;
    }

    private ChatModel delegate() {
        ChatModel model = router.resolveChatModel(UserContext.getUserId());
        if (model == null) {
            throw new BusinessException(503, "Language model is not configured");
        }
        return model;
    }
}
