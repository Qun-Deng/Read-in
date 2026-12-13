package com.readingagent.modules.ai.gateway;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiBudgetGuard.BudgetDecision;
import com.readingagent.modules.ai.gateway.AiRoutePlan.ModelEndpoint;
import com.readingagent.modules.ai.gateway.AiUsageLedger.CallStatus;
import com.readingagent.modules.ai.gateway.AiUsageLedger.CallType;
import com.readingagent.modules.ai.gateway.AiUsageLedger.UsageEvent;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.TokenUsage;
import com.readingagent.modules.ai.resilience.LlmResilienceGuard;
import com.readingagent.modules.ai.routing.UserAiModelRouter;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

/**
 * Central AI Gateway orchestrating model routing, budget enforcement, per-provider circuit
 * breaking, controlled fallback (strictly disabled for BYOK), streaming usage collection,
 * latency/TTFT measurement, and token/cost ledger recording.
 */
@Service
public class AiGatewayService {
    private static final Logger log = LoggerFactory.getLogger(AiGatewayService.class);

    private final UserAiModelRouter router;
    private final LlmResilienceGuard resilienceGuard;
    private final AiBudgetGuard budgetGuard;
    private final AiPricingCatalog pricingCatalog;
    private final AiUsageLedger usageLedger;
    private final AiGatewayProperties properties;

    public AiGatewayService(
            UserAiModelRouter router,
            LlmResilienceGuard resilienceGuard) {
        this(router, resilienceGuard, null, new AiPricingCatalog(), null, new AiGatewayProperties());
    }

    @Autowired
    public AiGatewayService(
            UserAiModelRouter router,
            LlmResilienceGuard resilienceGuard,
            AiBudgetGuard budgetGuard,
            AiPricingCatalog pricingCatalog,
            AiUsageLedger usageLedger,
            AiGatewayProperties properties) {
        this.router = router;
        this.resilienceGuard = resilienceGuard;
        this.budgetGuard = budgetGuard;
        this.pricingCatalog = pricingCatalog == null ? new AiPricingCatalog() : pricingCatalog;
        this.usageLedger = usageLedger;
        this.properties = properties == null ? new AiGatewayProperties() : properties;
    }

    public ChatResponse call(Prompt prompt) {
        Long userId = UserContext.getUserId();
        AiCallContext.Snapshot ctx = AiCallContext.current();
        AiRoutePlan plan = resolvePlan(userId, ctx);
        enforceBudget(userId, ctx, plan.primary(), CallType.CHAT);

        List<ModelEndpoint> attempts = attemptChain(plan);
        RuntimeException lastError = null;

        for (int i = 0; i < attempts.size(); i++) {
            ModelEndpoint endpoint = attempts.get(i);
            boolean fallbackUsed = i > 0;
            Prompt effective = adaptPromptForEndpoint(endpoint, prompt, false, properties.isStreamUsageEnabled());
            long startedAt = System.nanoTime();
            try {
                ChatResponse response = resilienceGuard != null
                        ? resilienceGuard.executeLlmForProvider(
                                endpoint.provider(), "chat.call", () -> endpoint.chatModel().call(effective))
                        : endpoint.chatModel().call(effective);

                long latencyMs = elapsedMs(startedAt);
                String actualModel = resolveResponseModel(response, endpoint.model());
                Usage providerUsage = response == null || response.getMetadata() == null
                        ? null : response.getMetadata().getUsage();
                String completionText = extractText(response);
                TokenUsage usage = TokenUsageEstimator.resolveChat(providerUsage, effective, completionText);
                BigDecimal costUsd = pricingCatalog.calculateCostUsd(actualModel, usage);

                recordEvent(userId, ctx, CallType.CHAT, endpoint.provider(), actualModel,
                        endpoint.byok(), fallbackUsed, CallStatus.SUCCESS, usage, costUsd, latencyMs, null, null);
                return response;
            } catch (RuntimeException exception) {
                long latencyMs = elapsedMs(startedAt);
                CallStatus status = classifyErrorStatus(exception);
                recordEvent(userId, ctx, CallType.CHAT, endpoint.provider(), endpoint.model(),
                        endpoint.byok(), fallbackUsed, status, TokenUsage.unknown(), null, latencyMs, null,
                        errorCode(exception));

                lastError = exception;
                if (!endpoint.byok() && i + 1 < attempts.size() && isFallbackEligible(exception)) {
                    log.warn("AI Gateway primary {}/{} failed ({}); falling back to {}/{}",
                            endpoint.provider(), endpoint.model(), errorCode(exception),
                            attempts.get(i + 1).provider(), attempts.get(i + 1).model());
                    continue;
                }
                throw exception;
            }
        }
        throw lastError == null ? new BusinessException(503, "Language model is not configured") : lastError;
    }

    public Flux<ChatResponse> stream(Prompt prompt) {
        Long userId = UserContext.getUserId();
        AiCallContext.Snapshot ctx = AiCallContext.current();
        AiRoutePlan plan = resolvePlan(userId, ctx);
        enforceBudget(userId, ctx, plan.primary(), CallType.CHAT_STREAM);

        List<ModelEndpoint> attempts = attemptChain(plan);
        return streamAttempt(userId, ctx, attempts, 0, prompt);
    }

    private Flux<ChatResponse> streamAttempt(
            Long userId,
            AiCallContext.Snapshot ctx,
            List<ModelEndpoint> attempts,
            int index,
            Prompt originalPrompt) {
        ModelEndpoint endpoint = attempts.get(index);
        boolean fallbackUsed = index > 0;
        Prompt effective = adaptPromptForEndpoint(endpoint, originalPrompt, true, properties.isStreamUsageEnabled());

        return Flux.defer(() -> {
            long startedAt = System.nanoTime();
            AtomicReference<Long> firstTokenMs = new AtomicReference<>();
            AtomicReference<Usage> lastUsage = new AtomicReference<>();
            AtomicReference<String> actualModel = new AtomicReference<>(endpoint.model());
            StringBuilder outputText = new StringBuilder();
            AtomicBoolean emittedAnyToken = new AtomicBoolean(false);
            AtomicBoolean recorded = new AtomicBoolean(false);

            Flux<ChatResponse> source;
            try {
                source = resilienceGuard != null
                        ? resilienceGuard.executeLlmStreamForProvider(
                                endpoint.provider(), "chat.stream", () -> endpoint.chatModel().stream(effective))
                        : endpoint.chatModel().stream(effective);
            } catch (RuntimeException exception) {
                recordStreamFailure(recorded, userId, ctx, endpoint, fallbackUsed, startedAt, exception);
                if (!endpoint.byok() && index + 1 < attempts.size() && isFallbackEligible(exception)) {
                    log.warn("AI Gateway stream setup {}/{} failed ({}); falling back to {}/{}",
                            endpoint.provider(), endpoint.model(), errorCode(exception),
                            attempts.get(index + 1).provider(), attempts.get(index + 1).model());
                    return streamAttempt(userId, ctx, attempts, index + 1, originalPrompt);
                }
                return Flux.error(exception);
            }

            return source
                    .doOnNext(chunk -> {
                        if (chunk == null) {
                            return;
                        }
                        ChatResponseMetadata metadata = chunk.getMetadata();
                        if (metadata != null) {
                            if (metadata.getModel() != null && !metadata.getModel().isBlank()) {
                                actualModel.set(metadata.getModel());
                            }
                            Usage u = metadata.getUsage();
                            if (TokenUsageEstimator.fromProviderUsage(u) != null) {
                                lastUsage.set(u);
                            }
                        }
                        String text = extractText(chunk);
                        if (text != null && !text.isEmpty()) {
                            emittedAnyToken.set(true);
                            firstTokenMs.compareAndSet(null, elapsedMs(startedAt));
                            outputText.append(text);
                        }
                    })
                    .doOnComplete(() -> {
                        if (recorded.compareAndSet(false, true)) {
                            long latencyMs = elapsedMs(startedAt);
                            String resolvedModel = actualModel.get();
                            TokenUsage usage = TokenUsageEstimator.resolveChat(
                                    lastUsage.get(), effective, outputText.toString());
                            BigDecimal costUsd = pricingCatalog.calculateCostUsd(resolvedModel, usage);
                            recordEvent(userId, ctx, CallType.CHAT_STREAM, endpoint.provider(), resolvedModel,
                                    endpoint.byok(), fallbackUsed, CallStatus.SUCCESS, usage, costUsd,
                                    latencyMs, firstTokenMs.get(), null);
                        }
                    })
                    .doOnCancel(() -> {
                        if (recorded.compareAndSet(false, true)) {
                            long latencyMs = elapsedMs(startedAt);
                            String resolvedModel = actualModel.get();
                            TokenUsage usage = outputText.isEmpty() && lastUsage.get() == null
                                    ? TokenUsage.unknown()
                                    : TokenUsageEstimator.resolveChat(lastUsage.get(), effective, outputText.toString());
                            BigDecimal costUsd = pricingCatalog.calculateCostUsd(resolvedModel, usage);
                            recordEvent(userId, ctx, CallType.CHAT_STREAM, endpoint.provider(), resolvedModel,
                                    endpoint.byok(), fallbackUsed, CallStatus.CANCELLED, usage, costUsd,
                                    latencyMs, firstTokenMs.get(), "CANCELLED");
                        }
                    })
                    .onErrorResume(error -> {
                        recordStreamFailure(recorded, userId, ctx, endpoint, fallbackUsed, startedAt, error);
                        // Only fall back if no tokens have been sent to the user yet.
                        if (!emittedAnyToken.get()
                                && !endpoint.byok()
                                && index + 1 < attempts.size()
                                && isFallbackEligible(error)) {
                            log.warn("AI Gateway stream {}/{} failed before first token ({}); falling back to {}/{}",
                                    endpoint.provider(), endpoint.model(), errorCode(error),
                                    attempts.get(index + 1).provider(), attempts.get(index + 1).model());
                            return streamAttempt(userId, ctx, attempts, index + 1, originalPrompt);
                        }
                        return Flux.error(error);
                    });
        });
    }

    private void recordStreamFailure(
            AtomicBoolean recorded,
            Long userId,
            AiCallContext.Snapshot ctx,
            ModelEndpoint endpoint,
            boolean fallbackUsed,
            long startedAt,
            Throwable error) {
        if (recorded.compareAndSet(false, true)) {
            long latencyMs = elapsedMs(startedAt);
            recordEvent(userId, ctx, CallType.CHAT_STREAM, endpoint.provider(), endpoint.model(),
                    endpoint.byok(), fallbackUsed, classifyErrorStatus(error), TokenUsage.unknown(),
                    null, latencyMs, null, errorCode(error));
        }
    }

    private AiRoutePlan resolvePlan(Long userId, AiCallContext.Snapshot ctx) {
        AiRoutePlan plan = router.resolveRoute(userId, ctx);
        if (plan != null && plan.primary() != null && plan.primary().chatModel() != null) {
            return plan;
        }
        // Compatibility path when UserAiModelRouter is mocked in unit tests with only resolveChatModel stubbed.
        ChatModel fallback = router.resolveChatModel(userId);
        if (fallback == null) {
            throw new BusinessException(503, "Language model is not configured");
        }
        String modelName = UserAiModelRouter.extractDefaultModelName(fallback);
        return new AiRoutePlan(new ModelEndpoint(UserAiModelRouter.SYSTEM_PROVIDER, modelName, fallback, false, false),
                List.of());
    }

    private void enforceBudget(Long userId, AiCallContext.Snapshot ctx, ModelEndpoint primary, CallType callType) {
        if (budgetGuard == null) {
            return;
        }
        BudgetDecision decision = budgetGuard.evaluate(userId, ctx.runId(), ctx.phase(), primary.byok());
        if (!decision.allowed()) {
            recordEvent(userId, ctx, callType, primary.provider(), primary.model(),
                    primary.byok(), false, CallStatus.BUDGET_BLOCKED, TokenUsage.unknown(), null, 0L, null,
                    decision.reasonCode());
            throw new BusinessException(429, decision.message());
        }
    }

    private void recordEvent(
            Long userId,
            AiCallContext.Snapshot ctx,
            CallType callType,
            String provider,
            String model,
            boolean byok,
            boolean fallbackUsed,
            CallStatus status,
            TokenUsage usage,
            BigDecimal costUsd,
            long latencyMs,
            Long firstTokenMs,
            String errorCode) {
        if (usageLedger == null) {
            return;
        }
        usageLedger.record(new UsageEvent(
                userId,
                ctx.runId(),
                ctx.sessionId(),
                ctx.requestId(),
                ctx.taskKind(),
                ctx.phase(),
                callType,
                provider,
                model,
                byok,
                fallbackUsed,
                status,
                usage,
                costUsd,
                latencyMs,
                firstTokenMs,
                errorCode));
    }

    public static Prompt adaptPromptForEndpoint(
            ModelEndpoint endpoint,
            Prompt prompt,
            boolean forStream,
            boolean streamUsageEnabled) {
        if (prompt == null) {
            return null;
        }
        ChatModel target = endpoint.chatModel();
        ChatOptions incoming = prompt.getOptions();
        ChatOptions delegateDefaults = target == null ? null : target.getDefaultOptions();
        String defaultModel = delegateDefaults == null ? null : delegateDefaults.getModel();
        String targetModel = endpoint.forceModelOption()
                ? endpoint.model()
                : defaultModel;

        if (incoming == null) {
            if (target instanceof OpenAiChatModel && (endpoint.forceModelOption() || (forStream && streamUsageEnabled))) {
                OpenAiChatOptions.Builder builder = OpenAiChatOptions.builder();
                String modelToUse = targetModel != null && !targetModel.isBlank() ? targetModel : endpoint.model();
                if (modelToUse != null && !modelToUse.isBlank()) {
                    builder.model(modelToUse);
                }
                if (forStream && streamUsageEnabled) {
                    builder.streamUsage(true);
                }
                return new Prompt(prompt.getInstructions(), builder.build());
            }
            return prompt;
        }

        if (incoming instanceof OpenAiChatOptions openAi) {
            boolean needsModel = endpoint.forceModelOption()
                    || ((openAi.getModel() == null || openAi.getModel().isBlank())
                            && targetModel != null && !targetModel.isBlank());
            boolean needsStreamUsage = forStream && streamUsageEnabled
                    && target instanceof OpenAiChatModel
                    && openAi.getStreamUsage() == null;
            if (!needsModel && !needsStreamUsage) {
                return prompt;
            }
            OpenAiChatOptions copy = openAi.copy();
            if (needsModel && targetModel != null && !targetModel.isBlank()) {
                copy.setModel(targetModel);
            }
            if (needsStreamUsage) {
                copy.setStreamUsage(true);
            }
            return new Prompt(prompt.getInstructions(), copy);
        }

        if (target instanceof OpenAiChatModel && incoming instanceof ToolCallingChatOptions toolOpts) {
            OpenAiChatOptions.Builder builder = OpenAiChatOptions.builder();
            String effectiveModel = endpoint.forceModelOption()
                    ? endpoint.model()
                    : ((toolOpts.getModel() != null && !toolOpts.getModel().isBlank())
                            ? toolOpts.getModel()
                            : defaultModel);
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
            if (forStream && streamUsageEnabled) {
                builder.streamUsage(true);
            }
            return new Prompt(prompt.getInstructions(), builder.build());
        }

        return prompt;
    }

    private static List<ModelEndpoint> attemptChain(AiRoutePlan plan) {
        List<ModelEndpoint> chain = new ArrayList<>(1 + plan.fallbacks().size());
        chain.add(plan.primary());
        if (!plan.primary().byok()) {
            chain.addAll(plan.fallbacks());
        }
        return chain;
    }

    private static boolean isFallbackEligible(Throwable error) {
        if (error instanceof CancellationException) {
            return false;
        }
        if (error instanceof BusinessException business) {
            return business.getCode() >= 500;
        }
        return true;
    }

    private static CallStatus classifyErrorStatus(Throwable error) {
        if (error instanceof CancellationException) {
            return CallStatus.CANCELLED;
        }
        if (error instanceof BusinessException business && business.getCode() == 503) {
            return CallStatus.CIRCUIT_OPEN;
        }
        return CallStatus.FAILED;
    }

    private static String errorCode(Throwable error) {
        if (error == null) {
            return "UNKNOWN";
        }
        if (error instanceof BusinessException business) {
            return "HTTP_" + business.getCode();
        }
        return error.getClass().getSimpleName();
    }

    private static String resolveResponseModel(ChatResponse response, String fallbackModel) {
        if (response != null && response.getMetadata() != null
                && response.getMetadata().getModel() != null
                && !response.getMetadata().getModel().isBlank()) {
            return response.getMetadata().getModel();
        }
        return fallbackModel;
    }

    private static String extractText(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            return "";
        }
        String text = response.getResult().getOutput().getText();
        return text == null ? "" : text;
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }
}
