package com.readingagent.modules.ai.routing;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.ai.gateway.AiGatewayProperties;
import com.readingagent.modules.ai.gateway.AiGatewayService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import reactor.core.scheduler.Schedulers;

@Configuration
@EnableConfigurationProperties(AiGatewayProperties.class)
public class AiRoutingConfig {
    private static final String HOOK_KEY = "read-in-user-context";

    @Bean
    @Primary
    public ChatModel userScopedChatModel(AiGatewayService gatewayService) {
        return new UserScopedChatModel(gatewayService);
    }

    @PostConstruct
    void registerReactorContextPropagation() {
        Schedulers.onScheduleHook(HOOK_KEY, runnable -> {
            Long capturedUserId = UserContext.getUserId();
            AiCallContext.Snapshot capturedAiContext = AiCallContext.currentOrNull();
            return () -> UserContext.runAs(capturedUserId,
                    () -> AiCallContext.runWith(capturedAiContext, runnable));
        });
    }

    @PreDestroy
    void unregisterReactorContextPropagation() {
        Schedulers.resetOnScheduleHook(HOOK_KEY);
    }
}
