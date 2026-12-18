package com.readingagent.modules.ai.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiBudgetGuard.BudgetDecision;
import com.readingagent.modules.ai.gateway.AiRoutePlan.ModelEndpoint;
import com.readingagent.modules.ai.gateway.AiUsageLedger.CallStatus;
import com.readingagent.modules.ai.gateway.AiUsageLedger.UsageEvent;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.UsageSource;
import com.readingagent.modules.ai.resilience.LlmResilienceGuard;
import com.readingagent.modules.ai.routing.UserAiModelRouter;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.scheduler.Schedulers;

class AiGatewayServiceTest {

    @Test
    void structuredProtocolIsAppliedOnlyToTheMatchingEndpoint() {
        var model = mock(OpenAiChatModel.class);
        var flash = new ModelEndpoint("system", "deepseek-flash", model, false, true);
        var other = new ModelEndpoint("fallback", "another-model", model, false, true);
        var prompt = new Prompt("JSON", AiGatewayService.structuredOptions(900));
        var effective = (OpenAiChatOptions) AiGatewayService.adaptPromptForEndpoint(flash, prompt, true, true).getOptions();
        assertThat(effective.getExtraBody().get("thinking")).isEqualTo(java.util.Map.of("type", "disabled"));
        assertThat(effective.getResponseFormat().getType().name()).isEqualTo("JSON_OBJECT");
        assertThat(effective.getMaxTokens()).isEqualTo(900);
        var fallback = (OpenAiChatOptions) AiGatewayService.adaptPromptForEndpoint(other, prompt, false, false).getOptions();
        assertThat(fallback.getExtraBody()).isNullOrEmpty();
        assertThat(fallback.getResponseFormat()).isNull();
        var missingInstruction = new Prompt("只返回一个对象", AiGatewayService.structuredOptions(900));
        assertThatThrownBy(() -> AiGatewayService.adaptPromptForEndpoint(flash, missingInstruction, false, false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("JSON");
    }

    @AfterEach
    void cleanup() {
        UserContext.clear();
        AiCallContext.clear();
    }

    @Test
    void budgetedStructuredRequestSurvivesSpringWireSerialization() {
        var http = RestClient.builder();
        var server = MockRestServiceServer.bindTo(http).build();
        server.expect(jsonPath("$.model").value("deepseek-flash"))
                .andExpect(jsonPath("$.max_tokens").value(900))
                .andExpect(jsonPath("$.max_completion_tokens").doesNotExist())
                .andExpect(jsonPath("$.response_format.type").value("json_object"))
                .andExpect(jsonPath("$.thinking.type").value("disabled"))
                .andRespond(withSuccess("""
                        {"model":"deepseek-flash","choices":[{"index":0,"finish_reason":"stop",
                        "message":{"role":"assistant","content":"{}"}}],
                        "usage":{"prompt_tokens":42,"completion_tokens":8,"total_tokens":50}}
                        """, MediaType.APPLICATION_JSON));
        var api = OpenAiApi.builder().baseUrl("https://fixture.invalid").apiKey("fixture")
                .restClientBuilder(http).build();
        var model = OpenAiChatModel.builder().openAiApi(api)
                .defaultOptions(OpenAiChatOptions.builder().model("deepseek-flash").build()).build();
        var router = mock(UserAiModelRouter.class);
        when(router.resolveRoute(any(), any())).thenReturn(new AiRoutePlan(
                new ModelEndpoint("system", "deepseek-flash", model, false, false), List.of()));
        var reservations = mock(BudgetReservations.class);
        var id = UUID.randomUUID();
        when(reservations.applies(false)).thenReturn(true);
        when(reservations.reserve(any(), any(), eq("deepseek-flash"), eq(false), eq(164), eq(900))).thenReturn(id);
        var gateway = new AiGatewayService(router, null, null, new AiPricingCatalog(), mock(AiUsageLedger.class), null);
        ReflectionTestUtils.setField(gateway, "reservations", reservations);
        var allowance = new TurnAllowance(() -> {}, 1, 1064, new java.math.BigDecimal("0.00112920"));
        AiCallContext.callWith(AiCallContext.Snapshot.empty().withAllowance(allowance),
                () -> gateway.call(new Prompt("JSON", AiGatewayService.structuredOptions(900))));
        assertThat(allowance.hasCalls(1)).isFalse();
        server.verify();
        verify(reservations).dispatch(id);
        var event = ArgumentCaptor.forClass(UsageEvent.class);
        verify(reservations).recordSafely(eq(id), event.capture());
        assertThat(event.getValue().costUsd()).isEqualByComparingTo("0.00002220");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void budgetedFallbackResolvesEachCapabilityAgainFromOriginalPrompt(boolean stream) {
        var properties = new Binder(new MapConfigurationPropertySource(Map.of(
                "ai.gateway.capabilities.deepseek-flash.disable-thinking", "false",
                "ai.gateway.capabilities[backup/deepseek-flash].json-object", "false",
                "ai.gateway.capabilities[backup/deepseek-flash].disable-thinking", "true",
                "ai.gateway.capabilities[gpt-4.1-mini].json-object", "true"
        ))).bind("ai.gateway", AiGatewayProperties.class).get();
        assertThat(properties.capabilitiesFor("other", "gpt-4.1-mini"))
                .isEqualTo(new AiGatewayProperties.ModelCapabilities(true, false));
        var router = mock(UserAiModelRouter.class);
        var first = mock(OpenAiChatModel.class);
        var second = mock(OpenAiChatModel.class);
        var reservations = mock(BudgetReservations.class);
        when(reservations.applies(false)).thenReturn(true);
        when(reservations.reserve(any(), any(), eq("deepseek-flash"), eq(false), eq(164), eq(900)))
                .thenReturn(UUID.randomUUID(), UUID.randomUUID());
        when(router.resolveRoute(any(), any())).thenReturn(new AiRoutePlan(
                new ModelEndpoint("system", "deepseek-flash", first, false, true),
                List.of(new ModelEndpoint("backup", "deepseek-flash", second, false, true))));
        var gateway = new AiGatewayService(router, null, null, new AiPricingCatalog(), mock(AiUsageLedger.class), properties);
        ReflectionTestUtils.setField(gateway, "reservations", reservations);
        var logical = new Prompt("JSON", AiGatewayService.structuredOptions(900));
        var failure = new IllegalStateException("unavailable");
        var success = chatResponse("{}", "deepseek-flash", 42, 8);
        var sent = ArgumentCaptor.forClass(Prompt.class);
        if (stream) {
            when(first.stream(any(Prompt.class))).thenReturn(Flux.error(failure));
            when(second.stream(any(Prompt.class))).thenReturn(Flux.just(success));
            assertThat(gateway.stream(logical).blockLast()).isSameAs(success);
            verify(first).stream(sent.capture());
            verify(second).stream(sent.capture());
        } else {
            when(first.call(any(Prompt.class))).thenThrow(failure);
            when(second.call(any(Prompt.class))).thenReturn(success);
            assertThat(gateway.call(logical)).isSameAs(success);
            verify(first).call(sent.capture());
            verify(second).call(sent.capture());
        }
        var primary = (OpenAiChatOptions) sent.getAllValues().getFirst().getOptions();
        var backup = (OpenAiChatOptions) sent.getAllValues().getLast().getOptions();
        assertThat(primary.getResponseFormat().getType().name()).isEqualTo("JSON_OBJECT");
        assertThat(primary.getExtraBody()).isNullOrEmpty();
        assertThat(backup.getResponseFormat()).isNull();
        assertThat(backup.getExtraBody()).containsOnlyKeys("thinking");
        assertThat(backup.getStreamUsage()).isEqualTo(stream);
        assertThat(backup.getToolContext()).isNullOrEmpty();
        verify(reservations, org.mockito.Mockito.times(2))
                .reserve(any(), any(), eq("deepseek-flash"), eq(false), eq(164), eq(900));
        verify(reservations, org.mockito.Mockito.times(2)).dispatch(any());
    }

    @Test
    void fallsBackToSecondaryProviderOnPrimaryFailureAndRecordsBothEvents() {
        UserAiModelRouter router = mock(UserAiModelRouter.class);
        ChatModel primaryModel = mock(ChatModel.class);
        ChatModel fallbackModel = mock(ChatModel.class);
        AiUsageLedger ledger = mock(AiUsageLedger.class);

        AiRoutePlan plan = new AiRoutePlan(
                new ModelEndpoint("provider-a", "gpt-4o", primaryModel, false, false),
                List.of(new ModelEndpoint("provider-b", "gpt-4o-mini", fallbackModel, false, false)));
        when(router.resolveRoute(any(), any())).thenReturn(plan);
        when(primaryModel.call(any(Prompt.class))).thenThrow(new IllegalStateException("upstream 502"));
        when(fallbackModel.call(any(Prompt.class))).thenReturn(chatResponse("fallback ok", "gpt-4o-mini", 100, 50));

        LlmResilienceGuard guard = new LlmResilienceGuard(
                Optional.of(smallBreakerRegistry()), Optional.of(ObservationRegistry.NOOP));
        AiGatewayService gateway = new AiGatewayService(
                router, guard, null, new AiPricingCatalog(), ledger, new AiGatewayProperties());

        ChatResponse response = UserContext.callAs(7L, () -> AiCallContext.callWith(
                new AiCallContext.Snapshot(88L, 12L, null, "CROSS_BOOK_COMPARE", AiPhase.ASSESS),
                () -> gateway.call(new Prompt("assess"))));

        assertThat(response.getResult().getOutput().getText()).isEqualTo("fallback ok");

        ArgumentCaptor<UsageEvent> events = ArgumentCaptor.forClass(UsageEvent.class);
        verify(ledger, org.mockito.Mockito.times(2)).record(events.capture());
        List<UsageEvent> recorded = events.getAllValues();
        assertThat(recorded.get(0).provider()).isEqualTo("provider-a");
        assertThat(recorded.get(0).status()).isEqualTo(CallStatus.FAILED);
        assertThat(recorded.get(0).fallbackUsed()).isFalse();
        assertThat(recorded.get(0).runId()).isEqualTo(88L);
        assertThat(recorded.get(0).phase()).isEqualTo(AiPhase.ASSESS);

        assertThat(recorded.get(1).provider()).isEqualTo("provider-b");
        assertThat(recorded.get(1).status()).isEqualTo(CallStatus.SUCCESS);
        assertThat(recorded.get(1).fallbackUsed()).isTrue();
        assertThat(recorded.get(1).usage().source()).isEqualTo(UsageSource.ACTUAL);
        assertThat(recorded.get(1).usage().totalTokens()).isEqualTo(150);
        assertThat(recorded.get(1).costUsd()).isNotNull();
    }

    @Test
    void neverSilentlyFallsBackAcrossProvidersForByokUsers() {
        UserAiModelRouter router = mock(UserAiModelRouter.class);
        ChatModel byokModel = mock(ChatModel.class);
        ChatModel otherModel = mock(ChatModel.class);
        AiUsageLedger ledger = mock(AiUsageLedger.class);

        // Even if someone tried to attach a fallback to a BYOK primary, AiRoutePlan strips fallbacks.
        AiRoutePlan plan = new AiRoutePlan(
                new ModelEndpoint("user-deepseek", "deepseek-v4-pro", byokModel, true, false),
                List.of(new ModelEndpoint("system", "gpt-4o-mini", otherModel, false, false)));
        assertThat(plan.fallbacks()).isEmpty();

        when(router.resolveRoute(any(), any())).thenReturn(plan);
        when(byokModel.call(any(Prompt.class))).thenThrow(new IllegalStateException("deepseek timeout"));

        AiGatewayService gateway = new AiGatewayService(
                router, null, null, new AiPricingCatalog(), ledger, new AiGatewayProperties());

        assertThatThrownBy(() -> UserContext.callAs(9L, () -> gateway.call(new Prompt("hello"))))
                .isInstanceOf(IllegalStateException.class);
        verify(otherModel, never()).call(any(Prompt.class));
    }

    @Test
    void blocksExecutionWith429AndRecordsLedgerWhenBudgetExceeded() {
        UserAiModelRouter router = mock(UserAiModelRouter.class);
        ChatModel model = mock(ChatModel.class);
        AiBudgetGuard budgetGuard = mock(AiBudgetGuard.class);
        AiUsageLedger ledger = mock(AiUsageLedger.class);

        when(router.resolveRoute(any(), any())).thenReturn(new AiRoutePlan(
                new ModelEndpoint("system", "gpt-4o-mini", model, false, false), List.of()));
        when(budgetGuard.evaluate(15L, 44L, AiPhase.ANSWER, false))
                .thenReturn(BudgetDecision.deny("DAILY_COST_LIMIT", "今日 AI 费用预算已用完", false));

        AiGatewayService gateway = new AiGatewayService(
                router, null, budgetGuard, new AiPricingCatalog(), ledger, new AiGatewayProperties());

        assertThatThrownBy(() -> UserContext.callAs(15L, () -> AiCallContext.callWith(
                new AiCallContext.Snapshot(44L, null, null, "LEGACY", AiPhase.ANSWER),
                () -> gateway.call(new Prompt("question")))))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(429);

        verify(model, never()).call(any(Prompt.class));
        ArgumentCaptor<UsageEvent> captor = ArgumentCaptor.forClass(UsageEvent.class);
        verify(ledger).record(captor.capture());
        assertThat(captor.getValue().status()).isEqualTo(CallStatus.BUDGET_BLOCKED);
        assertThat(captor.getValue().errorCode()).isEqualTo("DAILY_COST_LIMIT");
    }

    @Test
    void streamEnablesStreamUsageCapturesTtftAndFallsBackOnlyBeforeFirstToken() {
        UserAiModelRouter router = mock(UserAiModelRouter.class);
        OpenAiChatModel primary = mock(OpenAiChatModel.class);
        OpenAiChatModel fallback = mock(OpenAiChatModel.class);
        AiUsageLedger ledger = mock(AiUsageLedger.class);

        when(primary.getDefaultOptions()).thenReturn(OpenAiChatOptions.builder().model("gpt-4o").build());
        when(fallback.getDefaultOptions()).thenReturn(OpenAiChatOptions.builder().model("gpt-4o-mini").build());
        when(router.resolveRoute(any(), any())).thenReturn(new AiRoutePlan(
                new ModelEndpoint("openai", "gpt-4o", primary, false, true),
                List.of(new ModelEndpoint("system", "gpt-4o-mini", fallback, false, true))));
        when(primary.stream(any(Prompt.class))).thenReturn(Flux.error(new IllegalStateException("connect reset")));
        when(fallback.stream(any(Prompt.class))).thenReturn(Flux.just(
                chatResponse("你好", "gpt-4o-mini", 0, 0),
                chatResponse("世界", "gpt-4o-mini", 80, 20)));

        AiGatewayService gateway = new AiGatewayService(
                router, null, null, new AiPricingCatalog(), ledger, new AiGatewayProperties());

        List<ChatResponse> chunks = UserContext.callAs(5L, () -> AiCallContext.callWith(
                new AiCallContext.Snapshot(101L, null, null, "EXPLAIN_SELECTION", AiPhase.ANSWER),
                () -> gateway.stream(new Prompt("解释这句话")).collectList().block()));

        assertThat(chunks).hasSize(2);
        ArgumentCaptor<Prompt> promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(fallback).stream(promptCaptor.capture());
        OpenAiChatOptions opts = (OpenAiChatOptions) promptCaptor.getValue().getOptions();
        assertThat(opts.getStreamUsage()).isTrue();
        assertThat(opts.getModel()).isEqualTo("gpt-4o-mini");

        ArgumentCaptor<UsageEvent> events = ArgumentCaptor.forClass(UsageEvent.class);
        verify(ledger, org.mockito.Mockito.times(2)).record(events.capture());
        UsageEvent success = events.getAllValues().get(1);
        assertThat(success.status()).isEqualTo(CallStatus.SUCCESS);
        assertThat(success.fallbackUsed()).isTrue();
        assertThat(success.firstTokenMs()).isNotNull();
        assertThat(success.usage().source()).isEqualTo(UsageSource.ACTUAL);
        assertThat(success.usage().totalTokens()).isEqualTo(100);
    }

    @Test
    void cancellingBeforeAndAfterFirstTextPreservesUsageAttributionExactlyOnce() {
        var router = mock(UserAiModelRouter.class);
        var model = mock(ChatModel.class);
        var ledger = mock(AiUsageLedger.class);
        when(router.resolveRoute(any(), any())).thenReturn(new AiRoutePlan(
                new ModelEndpoint("system", "gpt-4o", model, false, false), List.of()));
        when(model.stream(any(Prompt.class))).thenReturn(Flux.never(),
                Flux.just(chatResponse("已生成一部分", "gpt-4o", 0, 0)).concatWith(Flux.never()));
        var gateway = new AiGatewayService(router, null, null, new AiPricingCatalog(), ledger, new AiGatewayProperties());
        for (long run : List.of(111L, 112L)) {
            var stream = UserContext.callAs(1L, () -> AiCallContext.callWith(
                    new AiCallContext.Snapshot(run, 7L, null, "LEGACY", AiPhase.ANSWER),
                    () -> gateway.stream(new Prompt("提问"))));
            var subscription = stream.subscribe();
            subscription.dispose();
            subscription.dispose();
        }
        var events = ArgumentCaptor.forClass(UsageEvent.class);
        verify(ledger, org.mockito.Mockito.timeout(5000).times(2)).record(events.capture());
        var records = events.getAllValues().stream().sorted(java.util.Comparator.comparing(UsageEvent::runId)).toList();
        assertThat(records).extracting(UsageEvent::runId).containsExactly(111L, 112L);
        assertThat(records).extracting(UsageEvent::status).containsOnly(CallStatus.CANCELLED);
        assertThat(records.getFirst().usage().source()).isEqualTo(UsageSource.UNKNOWN);
        assertThat(records.getLast().usage().source()).isEqualTo(UsageSource.ESTIMATED);
    }

    @Test
    void setupFailureSettlesOneFailedAttempt() {
        var router = mock(UserAiModelRouter.class);
        var model = mock(ChatModel.class);
        var ledger = mock(AiUsageLedger.class);
        when(router.resolveRoute(any(), any())).thenReturn(new AiRoutePlan(
                new ModelEndpoint("system", "deepseek-flash", model, false, false), List.of()));
        when(model.stream(any(Prompt.class))).thenThrow(new IllegalStateException("setup failed"));
        var gateway = new AiGatewayService(router, null, null, new AiPricingCatalog(), ledger, new AiGatewayProperties());
        assertThatThrownBy(() -> gateway.stream(new Prompt("test")).blockLast()).isInstanceOf(IllegalStateException.class);
        var event = ArgumentCaptor.forClass(UsageEvent.class);
        verify(ledger).record(event.capture());
        assertThat(event.getValue().status()).isEqualTo(CallStatus.FAILED);
    }

    @Test
    void exactTextHoldTracksSentLimitAndRejectsAlternateWaysToExpandIt() {
        var router = mock(UserAiModelRouter.class);
        var model = mock(OpenAiChatModel.class);
        var ledger = mock(AiUsageLedger.class);
        var reservations = mock(BudgetReservations.class);
        var id = UUID.randomUUID();
        when(reservations.applies(false)).thenReturn(true);
        when(reservations.reserve(any(), any(), eq("gpt-4o"), eq(false), eq(260), eq(10))).thenReturn(id);
        when(model.getDefaultOptions()).thenReturn(OpenAiChatOptions.builder().model("gpt-4o").maxCompletionTokens(10).build());
        when(router.resolveRoute(any(), any())).thenReturn(new AiRoutePlan(
                new ModelEndpoint("system", "gpt-4o", model, false, false), List.of()));
        when(model.call(any(Prompt.class))).thenReturn(chatResponse("ok", "gpt-4o", 107, 1));
        var gateway = new AiGatewayService(router, null, null, new AiPricingCatalog(), ledger, new AiGatewayProperties());
        ReflectionTestUtils.setField(gateway, "reservations", reservations);
        var multiple = OpenAiChatOptions.builder().build();
        multiple.setN(2);
        for (var options : List.of(multiple,
                OpenAiChatOptions.builder().extraBody(java.util.Map.of("max_tokens", 200)).build())) {
            assertThatThrownBy(() -> gateway.call(new Prompt("test", options))).isInstanceOf(BusinessException.class);
        }
        gateway.call(new Prompt("中文".repeat(100)));
        verify(reservations).dispatch(id);
        var sent = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(sent.capture());
        assertThat(((OpenAiChatOptions) sent.getValue().getOptions()).getMaxCompletionTokens()).isEqualTo(10);
        verify(reservations).recordSafely(eq(id), any());
    }

    @ParameterizedTest
    @EnumSource(value = CallStatus.class, names = {"SUCCESS", "FAILED", "CANCELLED"})
    void terminalSignalDoesNotBlockIoAndRacingCancelCannotSettleAgain(CallStatus status) throws Exception {
        var router = mock(UserAiModelRouter.class);
        var model = mock(ChatModel.class);
        var ledger = mock(AiUsageLedger.class);
        var reservations = mock(BudgetReservations.class);
        var id = UUID.randomUUID();
        when(reservations.applies(false)).thenReturn(true);
        when(reservations.reserve(any(), any(), eq("deepseek-flash"), eq(false), anyInt(), eq(4096))).thenReturn(id);
        when(router.resolveRoute(any(), any())).thenReturn(new AiRoutePlan(
                new ModelEndpoint("system", "deepseek-flash", model, false, false), List.of()));
        var sink = new AtomicReference<FluxSink<ChatResponse>>();
        when(model.stream(any(Prompt.class))).thenReturn(Flux.create(sink::set));
        var gateway = new AiGatewayService(router, new LlmResilienceGuard(), null,
                new AiPricingCatalog(), ledger, new AiGatewayProperties());
        ReflectionTestUtils.setField(gateway, "reservations", reservations);
        var started = new CompletableFuture<Boolean>();
        var release = new CompletableFuture<Void>();
        var settled = new CompletableFuture<UsageEvent>();
        doAnswer(invocation -> {
            started.complete(Schedulers.isInNonBlockingThread());
            release.get(5, TimeUnit.SECONDS);
            settled.complete(invocation.getArgument(1));
            return null;
        }).when(reservations).recordSafely(eq(id), any());
        var io = Schedulers.newSingle("reactor-http-nio");
        try {
            var future = gateway.stream(new Prompt("test")).collectList().toFuture();
            var returned = new CompletableFuture<Void>();
            io.schedule(() -> {
                sink.get().next(chatResponse("ok", "deepseek-flash", 15, 3));
                if (status == CallStatus.SUCCESS) sink.get().complete();
                else if (status == CallStatus.FAILED) sink.get().error(new IllegalStateException());
                else future.cancel(false);
                returned.complete(null);
            });
            assertThat(started.get(3, TimeUnit.SECONDS)).isFalse();
            returned.get(3, TimeUnit.SECONDS);
            if (status != CallStatus.CANCELLED) assertThat(future.isDone()).isFalse();
            future.cancel(false);
            release.complete(null);
            var event = settled.get(3, TimeUnit.SECONDS);
            assertThat(event.status()).isEqualTo(status);
            assertThat(event.usage().totalTokens()).isEqualTo(18);
            verify(reservations).dispatch(id);
            verify(reservations).recordSafely(eq(id), any());
        } finally {
            release.complete(null);
            io.dispose();
        }
    }

    @Test
    void doesNotSpliceFallbackAfterTokensAlreadyEmittedInStream() {
        UserAiModelRouter router = mock(UserAiModelRouter.class);
        ChatModel primary = mock(ChatModel.class);
        ChatModel fallback = mock(ChatModel.class);

        when(router.resolveRoute(any(), any())).thenReturn(new AiRoutePlan(
                new ModelEndpoint("provider-a", "gpt-4o", primary, false, false),
                List.of(new ModelEndpoint("provider-b", "gpt-4o-mini", fallback, false, false))));
        when(primary.stream(any(Prompt.class))).thenReturn(Flux.concat(
                Flux.just(chatResponse("已经输出半句", "gpt-4o", 0, 0)),
                Flux.error(new IllegalStateException("mid-stream disconnect"))));

        AiGatewayService gateway = new AiGatewayService(router, null);

        assertThatThrownBy(() -> gateway.stream(new Prompt("hi")).collectList().block())
                .isInstanceOf(IllegalStateException.class);
        verify(fallback, never()).stream(any(Prompt.class));
    }

    @Test
    void isolatesCircuitBreakersPerProvider() {
        LlmResilienceGuard guard = new LlmResilienceGuard(
                Optional.of(smallBreakerRegistry()), Optional.of(ObservationRegistry.NOOP));

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> guard.executeLlmForProvider("provider-a", "chat.call", () -> {
                throw new IllegalStateException("502");
            })).isInstanceOf(IllegalStateException.class);
        }

        assertThat(guard.providerState("provider-a")).contains(CircuitBreaker.State.OPEN);
        assertThat(guard.providerState("provider-b")).contains(CircuitBreaker.State.CLOSED);
        assertThat(guard.executeLlmForProvider("provider-b", "chat.call", () -> "healthy")).isEqualTo("healthy");
    }

    private static CircuitBreakerRegistry smallBreakerRegistry() {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowSize(4)
                .minimumNumberOfCalls(2)
                .failureRateThreshold(50f)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .ignoreExceptions(BusinessException.class)
                .build();
        return CircuitBreakerRegistry.of(config);
    }

    private static ChatResponse chatResponse(String text, String model, int promptTokens, int completionTokens) {
        Usage usage = new Usage() {
            @Override public Integer getPromptTokens() { return promptTokens; }
            @Override public Integer getCompletionTokens() { return completionTokens; }
            @Override public Integer getTotalTokens() { return promptTokens + completionTokens; }
            @Override public Object getNativeUsage() { return null; }
        };
        ChatResponseMetadata metadata = ChatResponseMetadata.builder()
                .model(model)
                .usage(usage)
                .build();
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))), metadata);
    }
}
