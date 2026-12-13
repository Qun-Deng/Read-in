package com.readingagent.modules.ai.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.readingagent.modules.ai.crypto.ApiKeyEncryptor;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.ai.gateway.AiGatewayProperties;
import com.readingagent.modules.ai.gateway.AiGatewayProperties.ProviderConfig;
import com.readingagent.modules.ai.gateway.AiGatewayProperties.RouteRule;
import com.readingagent.modules.ai.gateway.AiPhase;
import com.readingagent.modules.ai.gateway.AiRoutePlan;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.ObjectProvider;

class UserAiModelRouterTest {

    @Test
    @SuppressWarnings("unchecked")
    void resolvesTaskPhaseRouteBeforePhaseRouteBeforeDefaultWithFallbacks() {
        OpenAiChatModel systemModel = mock(OpenAiChatModel.class);
        when(systemModel.getDefaultOptions()).thenReturn(OpenAiChatOptions.builder().model("gpt-4o-mini").build());

        ObjectProvider<OpenAiChatModel> systemProvider = mock(ObjectProvider.class);
        when(systemProvider.getIfAvailable()).thenReturn(systemModel);

        AiGatewayProperties props = new AiGatewayProperties();
        props.getRouting().setEnabled(true);

        ProviderConfig deepseek = new ProviderConfig();
        deepseek.setEnabled(true);
        deepseek.setBaseUrl("https://api.deepseek.com");
        deepseek.setApiKey("sk-gateway-deepseek-key-123456");
        props.getRouting().setProviders(Map.of("deepseek", deepseek));

        RouteRule specific = new RouteRule();
        specific.setPrimary("deepseek/deepseek-v4-pro");
        specific.setFallbacks(List.of("system/gpt-4o-mini"));

        RouteRule phaseRule = new RouteRule();
        phaseRule.setPrimary("deepseek/deepseek-flash");
        phaseRule.setFallbacks(List.of("system/gpt-4o-mini"));

        RouteRule defaultRule = new RouteRule();
        defaultRule.setPrimary("system/gpt-4o-mini");

        props.getRouting().setRoutes(Map.of(
                "CROSS_BOOK_COMPARE:ASSESS", specific,
                "TITLE", phaseRule,
                "default", defaultRule));

        ObjectProvider<AiGatewayProperties> propsProvider = mock(ObjectProvider.class);
        when(propsProvider.getIfAvailable()).thenReturn(props);

        UserAiModelRouter router = new UserAiModelRouter(
                null, mock(ApiKeyEncryptor.class), systemProvider,
                "https://api.deepseek.com", null, null, propsProvider);

        // 1. Task:Phase match
        AiRoutePlan assessPlan = router.resolveRoute(null,
                new AiCallContext.Snapshot(1L, null, null, "CROSS_BOOK_COMPARE", AiPhase.ASSESS));
        assertThat(assessPlan.primary().provider()).isEqualTo("deepseek");
        assertThat(assessPlan.primary().model()).isEqualTo("deepseek-v4-pro");
        assertThat(assessPlan.primary().byok()).isFalse();
        assertThat(assessPlan.fallbacks()).hasSize(1);
        assertThat(assessPlan.fallbacks().getFirst().provider()).isEqualTo("system");
        assertThat(assessPlan.fallbacks().getFirst().model()).isEqualTo("gpt-4o-mini");

        // 2. Phase match
        AiRoutePlan titlePlan = router.resolveRoute(null,
                new AiCallContext.Snapshot(1L, null, null, "LEGACY", AiPhase.TITLE));
        assertThat(titlePlan.primary().provider()).isEqualTo("deepseek");
        assertThat(titlePlan.primary().model()).isEqualTo("deepseek-flash");

        // 3. Default match
        AiRoutePlan answerPlan = router.resolveRoute(null,
                new AiCallContext.Snapshot(1L, null, null, "EXPLAIN_SELECTION", AiPhase.ANSWER));
        assertThat(answerPlan.primary().provider()).isEqualTo("system");
        assertThat(answerPlan.primary().model()).isEqualTo("gpt-4o-mini");
        assertThat(answerPlan.fallbacks()).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void fallsBackToSystemDefaultWhenRoutingDisabled() {
        OpenAiChatModel systemModel = mock(OpenAiChatModel.class);
        when(systemModel.getDefaultOptions()).thenReturn(OpenAiChatOptions.builder().model("gpt-4o-mini").build());
        ObjectProvider<OpenAiChatModel> systemProvider = mock(ObjectProvider.class);
        when(systemProvider.getIfAvailable()).thenReturn(systemModel);

        AiGatewayProperties props = new AiGatewayProperties();
        props.getRouting().setEnabled(false);
        ObjectProvider<AiGatewayProperties> propsProvider = mock(ObjectProvider.class);
        when(propsProvider.getIfAvailable()).thenReturn(props);

        UserAiModelRouter router = new UserAiModelRouter(
                null, mock(ApiKeyEncryptor.class), systemProvider,
                "https://api.deepseek.com", null, null, propsProvider);

        AiRoutePlan plan = router.resolveRoute(null,
                new AiCallContext.Snapshot(1L, null, null, "CROSS_BOOK_COMPARE", AiPhase.ASSESS));
        assertThat(plan.primary().provider()).isEqualTo("system");
        assertThat(plan.primary().model()).isEqualTo("gpt-4o-mini");
        assertThat(plan.primary().forceModelOption()).isFalse();
    }
}
