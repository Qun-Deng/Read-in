package com.readingagent.modules.ai.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiUsageLedger.UsageEvent;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.UsageSource;
import com.readingagent.modules.ai.routing.UserAiModelRouter;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

class InterruptedUsageContractTest {
    @ParameterizedTest
    @EnumSource(UsageSource.class)
    void retainsOnlyObservedUsageAndCorrelatesOneFailure(UsageSource source) {
        var router = mock(UserAiModelRouter.class);
        var model = mock(ChatModel.class);
        var ledger = mock(AiUsageLedger.class);
        when(router.resolveRoute(any(), any())).thenReturn(new AiRoutePlan(
                new AiRoutePlan.ModelEndpoint("system", "gpt-4o", model, false, false), List.of()));
        var usage = mock(Usage.class);
        if (source == UsageSource.ACTUAL) {
            when(usage.getPromptTokens()).thenReturn(15);
            when(usage.getCompletionTokens()).thenReturn(5);
            when(usage.getTotalTokens()).thenReturn(20);
        }
        var partial = new ChatResponse(List.of(new Generation(new AssistantMessage("partial"))),
                ChatResponseMetadata.builder().model("gpt-4o").usage(usage).build());
        Flux<ChatResponse> failure = Flux.error(new IllegalStateException("private provider message"));
        when(model.stream(any(Prompt.class))).thenReturn(source == UsageSource.UNKNOWN
                ? failure : Flux.just(partial).concatWith(failure));
        var gateway = new AiGatewayService(router, null, null, new AiPricingCatalog(), ledger, new AiGatewayProperties());
        var id = UUID.randomUUID();
        var context = new AiCallContext.Snapshot(11L, 12L, id, "LEGACY", AiPhase.ANSWER);
        var stream = UserContext.callAs(13L, () -> AiCallContext.callWith(context,
                () -> gateway.stream(new Prompt("private prompt"))));
        assertThatThrownBy(() -> stream.blockLast()).isInstanceOf(IllegalStateException.class);
        var events = ArgumentCaptor.forClass(UsageEvent.class);
        verify(ledger).record(events.capture());
        var row = events.getValue();
        assertThat(row.requestId()).isEqualTo(id);
        assertThat(row.runId()).isEqualTo(11L);
        assertThat(row.sessionId()).isEqualTo(12L);
        assertThat(row.userId()).isEqualTo(13L);
        assertThat(row.phase()).isEqualTo(AiPhase.ANSWER);
        assertThat(row.status()).isEqualTo(AiUsageLedger.CallStatus.FAILED);
        assertThat(row.errorCode()).isEqualTo("IllegalStateException");
        assertThat(row.usage().source()).isEqualTo(source);
        if (source == UsageSource.UNKNOWN) {
            assertThat(row.firstTokenMs()).isNull();
            assertThat(row.costUsd()).isNull();
            assertThat(row.usage().totalTokens()).isNull();
        } else {
            assertThat(row.firstTokenMs()).isNotNegative();
            assertThat(row.costUsd()).isPositive();
            if (source == UsageSource.ACTUAL) assertThat(row.usage().totalTokens()).isEqualTo(20);
        }
    }
}
