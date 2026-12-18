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
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.ResponseFormat;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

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
    @Autowired
    private BudgetReservations reservations;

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
            Prompt effective = bounded(endpoint, adaptPromptForEndpoint(
                    endpoint, prompt, false, properties.isStreamUsageEnabled(), properties), ctx);
            String requestedModel = requestedModel(endpoint, effective);
            var authorization = reserve(userId,ctx,endpoint,effective,CallType.CHAT,fallbackUsed);
            UUID callId = authorization.id();
            long startedAt = System.nanoTime();
            try {
                Supplier<ChatResponse> send = () -> {
                    if (callId!=null) reservations.dispatch(callId);
                    return endpoint.chatModel().call(effective);
                };
                ChatResponse response = resilienceGuard != null
                        ? resilienceGuard.executeLlmForProvider(
                                endpoint.provider(), endpoint.byok(), "chat.call", send)
                        : send.get();

                long latencyMs = elapsedMs(startedAt);
                String actualModel = resolveResponseModel(response, requestedModel);
                Usage providerUsage = response == null || response.getMetadata() == null
                        ? null : response.getMetadata().getUsage();
                String completionText = extractText(response);
                TokenUsage usage = TokenUsageEstimator.resolveChat(providerUsage, effective, completionText, actualModel);
                BigDecimal costUsd = pricingCatalog.calculateCostUsd(actualModel, usage);
                calibrate(authorization, actualModel, usage, costUsd);

                recordEvent(callId,userId, ctx, CallType.CHAT, endpoint.provider(), actualModel,
                        endpoint.byok(), fallbackUsed, CallStatus.SUCCESS, usage, costUsd, latencyMs, null, null);
                return response;
            } catch (RuntimeException exception) {
                long latencyMs = elapsedMs(startedAt);
                CallStatus status = classifyErrorStatus(exception);
                recordEvent(callId,userId, ctx, CallType.CHAT, endpoint.provider(), requestedModel,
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
        return Flux.defer(() -> {
            var cancelled = new AtomicBoolean();
            Flux<ChatResponse> attempt = Flux.defer(() -> {
                AiRoutePlan plan = resolvePlan(userId, ctx);
                enforceBudget(userId, ctx, plan.primary(), CallType.CHAT_STREAM);
                return streamAttempt(userId, ctx, attemptChain(plan), 0, prompt, cancelled);
            });
            // Route lookup, admission and dispatch may also use JDBC.
            if (Schedulers.isInNonBlockingThread()) attempt = attempt.subscribeOn(Schedulers.boundedElastic());
            return attempt.doOnCancel(() -> cancelled.set(true));
        });
    }

    private Flux<ChatResponse> streamAttempt(
            Long userId, AiCallContext.Snapshot ctx, List<ModelEndpoint> attempts, int index, Prompt originalPrompt,
            AtomicBoolean cancelled) {
        if (cancelled.get()) return Flux.empty();
        ModelEndpoint endpoint = attempts.get(index);
        boolean fallbackUsed = index > 0;
        Prompt effective = bounded(endpoint, adaptPromptForEndpoint(
                endpoint, originalPrompt, true, properties.isStreamUsageEnabled(), properties), ctx);
        String requestedModel = requestedModel(endpoint, effective);
        var authorization = reserve(userId, ctx, endpoint, effective, CallType.CHAT_STREAM, fallbackUsed);
        UUID callId = authorization.id();
        long startedAt = System.nanoTime();
        AtomicReference<Long> firstTokenMs = new AtomicReference<>();
        AtomicReference<Usage> lastUsage = new AtomicReference<>();
        AtomicReference<String> actualModel = new AtomicReference<>(requestedModel);
        StringBuffer outputText = new StringBuffer();

        Supplier<Flux<ChatResponse>> send = () -> UserContext.callAs(userId, () -> AiCallContext.callWith(ctx, () -> {
            if (cancelled.get()) throw new CancellationException();
            if (callId != null) reservations.dispatch(callId);
            return endpoint.chatModel().stream(effective);
        }));
        Flux<ChatResponse> source = Flux.defer(() -> resilienceGuard == null ? send.get()
                : resilienceGuard.executeLlmStreamForProvider(endpoint.provider(), endpoint.byok(), "chat.stream", send))
                .doOnNext(chunk -> {
                    actualModel.set(resolveResponseModel(chunk, actualModel.get()));
                    Usage usage = chunk.getMetadata() == null ? null : chunk.getMetadata().getUsage();
                    if (TokenUsageEstimator.fromProviderUsage(usage) != null) lastUsage.set(usage);
                    String text = extractText(chunk);
                    if (!text.isEmpty()) {
                        firstTokenMs.compareAndSet(null, elapsedMs(startedAt));
                        outputText.append(text);
                    }
                });

        BiFunction<CallStatus, String, Mono<Void>> settle = (status, code) -> {
            long latency = elapsedMs(startedAt);
            String model = actualModel.get();
            Usage observed = lastUsage.get();
            Long ttft = firstTokenMs.get();
            return Mono.<Void>fromRunnable(() -> {
                TokenUsage usage = status != CallStatus.SUCCESS && ttft == null && observed == null
                        ? TokenUsage.unknown()
                        : TokenUsageEstimator.resolveChat(observed, effective, outputText.toString(), model);
                var cost = pricingCatalog.calculateCostUsd(model, usage);
                if (status == CallStatus.SUCCESS) calibrate(authorization, model, usage, cost);
                recordEvent(callId, userId, ctx, CallType.CHAT_STREAM, endpoint.provider(), model,
                        endpoint.byok(), fallbackUsed, status, usage, cost,
                        latency, ttft, code);
            }).subscribeOn(Schedulers.boundedElastic()).onErrorResume(failure -> {
                // Never replay a provider call on settlement/scheduling failure. Retain the hold.
                log.error("Stream settlement requires reconciliation callId={} requestId={} cause={}",
                        callId, ctx.requestId(), errorCode(failure));
                return Mono.empty();
            });
        };

        // usingWhen arbitrates completion/error/cancel once per attempt. It waits for cleanup
        // before signalling termination or admitting a fallback, even for synchronous setup errors.
        return Flux.usingWhen(Mono.just(source), stream -> stream,
                ignored -> settle.apply(CallStatus.SUCCESS, null),
                (ignored, error) -> settle.apply(classifyErrorStatus(error), errorCode(error)),
                ignored -> settle.apply(CallStatus.CANCELLED, "CANCELLED"))
                .onErrorResume(error -> {
                    if (cancelled.get()) return Flux.empty();
                    if (firstTokenMs.get() != null || endpoint.byok() || index + 1 >= attempts.size()
                            || !isFallbackEligible(error)) return Flux.error(error);
                    log.warn("AI Gateway stream {}/{} failed before first token ({}); falling back to {}/{}",
                            endpoint.provider(), endpoint.model(), errorCode(error),
                            attempts.get(index + 1).provider(), attempts.get(index + 1).model());
                    return streamAttempt(userId, ctx, attempts, index + 1, originalPrompt, cancelled);
                });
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

    private Prompt bounded(ModelEndpoint endpoint, Prompt prompt, AiCallContext.Snapshot ctx) {
        if (ctx.allowance() == null && (reservations == null || !reservations.applies(endpoint.byok()))) return prompt;
        var options=prompt.getOptions();
        var defaults=endpoint.chatModel().getDefaultOptions();
        if (overridesAuthorization(options) || overridesAuthorization(defaults)) {
            throw new BusinessException(400, "额外参数不能覆盖模型预算");
        }
        Integer candidates = options instanceof OpenAiChatOptions ai ? ai.getN() : null;
        if (candidates == null && defaults instanceof OpenAiChatOptions ai) candidates = ai.getN();
        if (candidates != null && candidates != 1) {
            throw new BusinessException(400, "预算调用仅允许单个候选结果");
        }
        if (outputBound(options)!=null) {
            if (outputBound(options)<=0) throw new BusinessException(400,"无效的模型输出上限");
            return prompt;
        }
        Integer configured=outputBound(defaults);
        int cap=configured!=null && configured>0 ? configured : 4096;
        if (options instanceof OpenAiChatOptions || options == null && defaults instanceof OpenAiChatOptions) {
            var copy = options instanceof OpenAiChatOptions ai ? ai.copy() : OpenAiChatOptions.builder().build();
            if (defaults instanceof OpenAiChatOptions d && d.getMaxCompletionTokens()!=null) copy.setMaxCompletionTokens(cap);
            else copy.setMaxTokens(cap);
            return new Prompt(prompt.getInstructions(),copy);
        }
        var builder=ToolCallingChatOptions.builder().maxTokens(cap);
        if (options!=null) {
            if (options.getModel()!=null) builder.model(options.getModel());
            if (options.getTemperature()!=null) builder.temperature(options.getTemperature());
            if (options.getTopP()!=null) builder.topP(options.getTopP());
            if (options.getTopK()!=null) builder.topK(options.getTopK());
            if (options.getFrequencyPenalty()!=null) builder.frequencyPenalty(options.getFrequencyPenalty());
            if (options.getPresencePenalty()!=null) builder.presencePenalty(options.getPresencePenalty());
            if (options.getStopSequences()!=null) builder.stopSequences(options.getStopSequences());
            if (options instanceof ToolCallingChatOptions tools) {
                if (tools.getToolCallbacks()!=null) builder.toolCallbacks(tools.getToolCallbacks());
                if (tools.getToolNames()!=null) builder.toolNames(tools.getToolNames());
                if (tools.getToolContext()!=null) builder.toolContext(tools.getToolContext());
                if (tools.getInternalToolExecutionEnabled()!=null) builder.internalToolExecutionEnabled(tools.getInternalToolExecutionEnabled());
            }
        }
        return new Prompt(prompt.getInstructions(),builder.build());
    }

    private static boolean overridesAuthorization(ChatOptions options) {
        if (!(options instanceof OpenAiChatOptions ai) || ai.getExtraBody() == null) return false;
        return ai.getExtraBody().keySet().stream().anyMatch(
                Set.of("model", "messages", "max_tokens", "max_completion_tokens", "n")::contains);
    }

    static Integer outputBound(ChatOptions options) {
        if (options instanceof OpenAiChatOptions ai && ai.getMaxCompletionTokens()!=null) return ai.getMaxCompletionTokens();
        return options==null ? null : options.getMaxTokens();
    }

    private static String requestedModel(ModelEndpoint endpoint, Prompt prompt) {
        String model = prompt.getOptions() == null ? null : prompt.getOptions().getModel();
        return model == null || model.isBlank() ? endpoint.model() : model;
    }

    private record Authorization(UUID id, UUID auditId, String model, BudgetReservations.PromptBudget budget) {}

    private void calibrate(Authorization auth, String actualModel, TokenUsage usage, BigDecimal cost) {
        var budget = auth.budget();
        if (budget == null || !usage.completeReceipt()) return;
        boolean matched = auth.model() != null && auth.model().equals(actualModel);
        if (!matched || usage.promptTokens() > budget.inputLimit() || usage.completionTokens() > budget.outputLimit()) {
            log.warn("AI authorization drift callId={} policy={} modelMatches={} input={}/{} output={}/{}",
                    auth.auditId(), budget.policy(), matched, usage.promptTokens(), budget.inputLimit(),
                    usage.completionTokens(), budget.outputLimit());
        }
        if (!log.isDebugEnabled()) return;
        log.debug("AI calibration callId={} modelMatches={} estimateDelta={} usageUsdAtReservedRates={} receiptRates={} usageUsd={}",
                auth.auditId(), matched, usage.promptTokens() - budget.estimatedInput(),
                pricingCatalog.calculateCostUsd(auth.model(), usage), pricingCatalog.resolve(actualModel).orElse(null), cost);
    }

    private Authorization reserve(Long user,AiCallContext.Snapshot ctx,ModelEndpoint endpoint,Prompt prompt,
                         CallType type,boolean fallback) {
        boolean shared = reservations != null && reservations.applies(endpoint.byok());
        String model = requestedModel(endpoint, prompt);
        if (!shared && ctx.allowance() == null) return new Authorization(null, null, model, null);
        var budget = BudgetReservations.promptBudget(prompt, model, endpoint.chatModel().getDefaultOptions());
        if (ctx.allowance() != null) ctx.allowance().reserve(budget, model, pricingCatalog);
        try {
            UUID id = shared ? reservations.reserve(user,ctx,model,endpoint.byok(),budget.inputLimit(),budget.outputLimit()) : null;
            // Turn-only reservations have no database id. Correlate their diagnostics without dispatching one.
            UUID auditId = id == null ? UUID.randomUUID() : id;
            if (log.isDebugEnabled()) {
                log.debug("AI authorization callId={} provider={} model={} fallback={} policy={} byteEnvelope={} estimator={} countedText={} estimatedInput={} inputLimit={} outputLimit={} rates={} usd={}",
                        auditId, endpoint.provider(), model, fallback, budget.policy(), budget.byteEnvelope(), budget.estimator(), budget.countedText(),
                        budget.estimatedInput(), budget.inputLimit(), budget.outputLimit(),
                        pricingCatalog.resolve(model).orElse(null),
                        pricingCatalog.costForTokens(model, budget.inputLimit(), budget.outputLimit()));
            }
            return new Authorization(id, auditId, model, budget);
        } catch (BusinessException denied) {
            recordEvent(null,user,ctx,type,endpoint.provider(),model,endpoint.byok(),fallback,
                    CallStatus.BUDGET_BLOCKED,TokenUsage.unknown(),null,0,null,"RESERVATION_DENIED");
            throw denied;
        }
    }

    private void enforceBudget(Long userId, AiCallContext.Snapshot ctx, ModelEndpoint primary, CallType callType) {
        if (reservations != null || budgetGuard == null) {
            return;
        }
        BudgetDecision decision = budgetGuard.evaluate(userId, ctx.runId(), ctx.phase(), primary.byok());
        if (!decision.allowed()) {
            recordEvent(null,userId, ctx, callType, primary.provider(), primary.model(),
                    primary.byok(), false, CallStatus.BUDGET_BLOCKED, TokenUsage.unknown(), null, 0L, null,
                    decision.reasonCode());
            throw new BusinessException(429, decision.message());
        }
    }

    private void recordEvent(
            UUID callId,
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
        var event = new UsageEvent(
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
                errorCode);
        if (callId==null) usageLedger.record(event);
        else reservations.recordSafely(callId,event);
    }

    // The logical request declares the output contract, not a provider. Apply supported
    // wire options only after routing, independently for each fallback attempt.
    private static final String JSON_OBJECT = "readingagent.jsonObject";

    public static ToolCallingChatOptions structuredOptions(int maxTokens) {
        return ToolCallingChatOptions.builder().maxTokens(maxTokens)
                .toolContext(Map.of(JSON_OBJECT, true)).build();
    }

    public static Prompt adaptPromptForEndpoint(
            ModelEndpoint endpoint,
            Prompt prompt,
            boolean forStream,
            boolean streamUsageEnabled) {
        return adaptPromptForEndpoint(endpoint, prompt, forStream, streamUsageEnabled, new AiGatewayProperties());
    }

    private static Prompt adaptPromptForEndpoint(ModelEndpoint endpoint, Prompt prompt, boolean forStream,
                                                  boolean streamUsageEnabled, AiGatewayProperties properties) {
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
                    && openAi.getStreamOptions() == null;
            boolean marked = target instanceof OpenAiChatModel && openAi.getToolContext() != null
                    && openAi.getToolContext().containsKey(JSON_OBJECT);
            if (!needsModel && !needsStreamUsage && !marked) {
                return prompt;
            }
            OpenAiChatOptions copy = openAi.copy();
            if (needsModel && targetModel != null && !targetModel.isBlank()) {
                copy.setModel(targetModel);
            }
            if (needsStreamUsage) {
                copy.setStreamUsage(true);
            }
            if (marked) applyStructuredOptions(endpoint, prompt, copy, properties);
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
            var options = builder.build();
            applyStructuredOptions(endpoint, prompt, options, properties);
            return new Prompt(prompt.getInstructions(), options);
        }

        return prompt;
    }

    private static void applyStructuredOptions(ModelEndpoint endpoint, Prompt prompt, OpenAiChatOptions options,
                                               AiGatewayProperties properties) {
        if (options.getToolContext() == null || !options.getToolContext().containsKey(JSON_OBJECT)) return;
        var context = new LinkedHashMap<>(options.getToolContext());
        options.setToolContext(context);
        if (!Boolean.TRUE.equals(context.remove(JSON_OBJECT))) return;
        String model = options.getModel();
        if (model == null || model.isBlank()) model = endpoint.model();
        var capabilities = properties.capabilitiesFor(endpoint.provider(), model);
        if (capabilities.jsonObject()) {
            if (prompt.getInstructions().stream().noneMatch(message -> message.getText() != null
                    && message.getText().toLowerCase(java.util.Locale.ROOT).contains("json"))) {
                throw new IllegalArgumentException("JSON output mode requires an explicit JSON instruction");
            }
            options.setResponseFormat(new ResponseFormat(ResponseFormat.Type.JSON_OBJECT, null));
        }
        if (capabilities.disableThinking()) {
            var body = new LinkedHashMap<String, Object>();
            if (options.getExtraBody() != null) body.putAll(options.getExtraBody());
            body.put("thinking", Map.of("type", "disabled"));
            options.setExtraBody(body);
        }
        log.debug("AI structured provider={} model={} jsonObject={} disableThinking={}",
                endpoint.provider(), model, capabilities.jsonObject(), capabilities.disableThinking());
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
