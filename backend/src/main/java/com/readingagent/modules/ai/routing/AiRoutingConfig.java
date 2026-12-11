package com.readingagent.modules.ai.routing;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.resilience.LlmResilienceGuard;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.Optional;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import reactor.core.scheduler.Schedulers;

@Configuration
public class AiRoutingConfig {
    private static final String HOOK_KEY = "read-in-user-context";

    @Bean
    @Primary
    public ChatModel userScopedChatModel(
            UserAiModelRouter router,
            Optional<LlmResilienceGuard> resilienceGuard) {
        return new UserScopedChatModel(router, resilienceGuard.orElse(null));
    }

    @PostConstruct
    void registerReactorContextPropagation() {
        Schedulers.onScheduleHook(HOOK_KEY, runnable -> {
            Long capturedUserId = UserContext.getUserId();
            return () -> UserContext.runAs(capturedUserId, runnable);
        });
    }

    @PreDestroy
    void unregisterReactorContextPropagation() {
        Schedulers.resetOnScheduleHook(HOOK_KEY);
    }
}
