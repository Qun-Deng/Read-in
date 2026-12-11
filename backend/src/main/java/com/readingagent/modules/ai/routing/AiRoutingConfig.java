package com.readingagent.modules.ai.routing;

import com.readingagent.common.security.UserContext;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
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
    public ChatModel userScopedChatModel(UserAiModelRouter router) {
        return new UserScopedChatModel(router);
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
