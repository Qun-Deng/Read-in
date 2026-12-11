package com.readingagent.modules.ai.routing;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

/**
 * Primary {@link ChatModel} bean that dynamically routes calls and streams to the active user's
 * DeepSeek account or the system default. Embeddings use the existing server configuration.
 */
public class UserScopedChatModel implements ChatModel {
    private final UserAiModelRouter router;

    public UserScopedChatModel(UserAiModelRouter router) {
        this.router = router;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        return delegate().call(prompt);
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return delegate().stream(prompt);
    }

    @Override
    public ChatOptions getDefaultOptions() {
        // ChatClient snapshots defaults at construction, before a reader is authenticated.
        // Let the selected delegate apply its own defaults at call time.
        return null;
    }

    private ChatModel delegate() {
        ChatModel model = router.resolveChatModel(UserContext.getUserId());
        if (model == null) {
            throw new BusinessException(503, "Language model is not configured");
        }
        return model;
    }
}
