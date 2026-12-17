package com.readingagent.modules.pipeline.embedding;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiBudgetGuard;
import com.readingagent.modules.ai.gateway.BudgetReservations;
import com.readingagent.modules.ai.gateway.AiBudgetGuard.BudgetDecision;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.ai.gateway.AiPhase;
import com.readingagent.modules.ai.gateway.AiPricingCatalog;
import com.readingagent.modules.ai.gateway.AiUsageLedger;
import com.readingagent.modules.ai.gateway.AiUsageLedger.CallStatus;
import com.readingagent.modules.ai.gateway.AiUsageLedger.CallType;
import com.readingagent.modules.ai.gateway.AiUsageLedger.UsageEvent;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.TokenUsage;
import com.readingagent.modules.ai.resilience.LlmResilienceGuard;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Embeddings from any OpenAI-compatible endpoint (OpenAI, or a local text-embeddings-inference server).
 * With zero-pad enabled, a model with fewer dimensions than the vector column is padded with zeros,
 * which leaves every cosine similarity unchanged.
 *
 * <p>Registered unconditionally: the OpenAI starter always provides an EmbeddingModel, and a
 * {@code @ConditionalOnBean} on a scanned component is evaluated before auto-configuration, so it
 * never saw that model and left the application without an embedding client.
 */
@Service
public class SpringAiEmbeddingClient implements EmbeddingClient {
    private static final Logger log = LoggerFactory.getLogger(SpringAiEmbeddingClient.class);
    private static final long UNAVAILABLE_COOLDOWN_MS = Duration.ofMinutes(10).toMillis();
    private static final String EMBEDDING_PROVIDER = "embedding";

    private final EmbeddingModel embeddingModel;
    private final String modelName;
    private final int dimensions;
    private final String queryInstruction;
    private final boolean zeroPad;
    private final LlmResilienceGuard resilienceGuard;
    private final AiBudgetGuard budgetGuard;
    private final AiPricingCatalog pricingCatalog;
    private final AiUsageLedger usageLedger;
    @Autowired
    private BudgetReservations reservations;
    private final AtomicLong unavailableUntilMs = new AtomicLong(0L);

    public SpringAiEmbeddingClient(
            EmbeddingModel embeddingModel,
            @Value("${pipeline.embedding.model}") String modelName,
            @Value("${pipeline.embedding.expected-dimensions}") int dimensions,
            @Value("${pipeline.embedding.query-instruction:}") String queryInstruction,
            @Value("${pipeline.embedding.zero-pad:false}") boolean zeroPad) {
        this(embeddingModel, modelName, dimensions, queryInstruction, zeroPad, Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty());
    }

    public SpringAiEmbeddingClient(
            EmbeddingModel embeddingModel,
            String modelName,
            int dimensions,
            String queryInstruction,
            boolean zeroPad,
            Optional<LlmResilienceGuard> resilienceGuard) {
        this(embeddingModel, modelName, dimensions, queryInstruction, zeroPad, resilienceGuard,
                Optional.empty(), Optional.empty(), Optional.empty());
    }

    @Autowired
    public SpringAiEmbeddingClient(
            EmbeddingModel embeddingModel,
            @Value("${pipeline.embedding.model}") String modelName,
            @Value("${pipeline.embedding.expected-dimensions}") int dimensions,
            @Value("${pipeline.embedding.query-instruction:}") String queryInstruction,
            @Value("${pipeline.embedding.zero-pad:false}") boolean zeroPad,
            Optional<LlmResilienceGuard> resilienceGuard,
            Optional<AiBudgetGuard> budgetGuard,
            Optional<AiPricingCatalog> pricingCatalog,
            Optional<AiUsageLedger> usageLedger) {
        this.embeddingModel = embeddingModel;
        this.modelName = modelName;
        this.dimensions = dimensions;
        this.queryInstruction = queryInstruction == null ? "" : queryInstruction;
        this.zeroPad = zeroPad;
        this.resilienceGuard = resilienceGuard == null ? null : resilienceGuard.orElse(null);
        this.budgetGuard = budgetGuard == null ? null : budgetGuard.orElse(null);
        this.pricingCatalog = pricingCatalog == null ? new AiPricingCatalog()
                : pricingCatalog.orElseGet(AiPricingCatalog::new);
        this.usageLedger = usageLedger == null ? null : usageLedger.orElse(null);
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        long now = System.currentTimeMillis();
        if (unavailableUntilMs.get() > now) {
            throw new IllegalStateException("Embedding endpoint temporarily disabled after non-transient 404");
        }
        Long userId = UserContext.getUserId();
        AiCallContext.Snapshot ctx = AiCallContext.current();
        if (reservations == null && budgetGuard != null) {
            BudgetDecision decision = budgetGuard.evaluate(userId, ctx.runId(), AiPhase.EMBEDDING, false);
            if (!decision.allowed()) {
                recordUsage(null,userId, ctx, modelName, CallStatus.BUDGET_BLOCKED, TokenUsage.unknown(), null, 0L,
                        decision.reasonCode());
                throw new BusinessException(429, decision.message());
            }
        }

        var callId=reservations==null || !reservations.applies(false) ? null
                : reservations.reserve(userId,ctx.withPhase(AiPhase.EMBEDDING),modelName,false,
                        BudgetReservations.embeddingBound(texts),0);
        long startedAt = System.nanoTime();
        List<float[]> vectors;
        Usage providerUsage = null;
        String resolvedModel = modelName;
        try {
            java.util.function.Supplier<EmbedResult> send=()->{
                if (callId!=null) reservations.dispatch(callId);
                return invokeEmbedding(texts);
            };
            EmbedResult callResult = resilienceGuard != null
                    ? resilienceGuard.executeEmbedding("embedding.batch", send) : send.get();
            vectors = callResult.vectors();
            providerUsage = callResult.usage();
            resolvedModel = callResult.model();

            long latencyMs = Math.max(0L, (System.nanoTime() - startedAt) / 1_000_000L);
            TokenUsage usage = TokenUsageEstimator.resolveEmbedding(providerUsage, texts);
            BigDecimal costUsd = pricingCatalog.calculateCostUsd(resolvedModel, usage);
            recordUsage(callId,userId, ctx, resolvedModel, CallStatus.SUCCESS, usage, costUsd, latencyMs, null);
        } catch (RuntimeException exception) {
            long latencyMs = Math.max(0L, (System.nanoTime() - startedAt) / 1_000_000L);
            CallStatus status = (exception instanceof BusinessException b && b.getCode() == 503)
                    ? CallStatus.CIRCUIT_OPEN
                    : CallStatus.FAILED;
            recordUsage(callId,userId, ctx, resolvedModel, status, TokenUsage.unknown(), null, latencyMs,
                    exception.getClass().getSimpleName());
            if (isNonTransientUnavailable(exception)) {
                unavailableUntilMs.set(now + UNAVAILABLE_COOLDOWN_MS);
                log.info("Embedding model '{}' returned non-transient unavailable error; pausing embedding calls for 10m",
                        modelName);
            }
            throw exception;
        }
        if (!zeroPad) {
            return vectors;
        }
        List<float[]> padded = new ArrayList<>(vectors.size());
        for (float[] vector : vectors) {
            padded.add(vector.length < dimensions ? Arrays.copyOf(vector, dimensions) : vector);
        }
        return padded;
    }

    private EmbedResult invokeEmbedding(List<String> texts) {
        EmbeddingResponse response = embeddingModel.embedForResponse(texts);
        if (response != null && response.getResults() != null && !response.getResults().isEmpty()) {
            List<float[]> vectors = response.getResults().stream()
                    .map(Embedding::getOutput)
                    .toList();
            Usage usage = response.getMetadata() == null ? null : response.getMetadata().getUsage();
            String respModel = (response.getMetadata() != null
                    && response.getMetadata().getModel() != null
                    && !response.getMetadata().getModel().isBlank())
                    ? response.getMetadata().getModel()
                    : modelName;
            return new EmbedResult(vectors, usage, respModel);
        }
        // Fallback for unit-test mocks that only stub EmbeddingModel.embed(List).
        return new EmbedResult(embeddingModel.embed(texts), null, modelName);
    }

    private record EmbedResult(List<float[]> vectors, Usage usage, String model) {
    }

    private void recordUsage(
            java.util.UUID callId,
            Long userId,
            AiCallContext.Snapshot ctx,
            String resolvedModel,
            CallStatus status,
            TokenUsage usage,
            BigDecimal costUsd,
            long latencyMs,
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
                AiPhase.EMBEDDING,
                CallType.EMBEDDING,
                EMBEDDING_PROVIDER,
                resolvedModel == null || resolvedModel.isBlank() ? modelName : resolvedModel,
                false,
                false,
                status,
                usage,
                costUsd,
                latencyMs,
                null,
                errorCode);
        if (callId==null) usageLedger.record(event);
        else reservations.recordSafely(callId,event);
    }

    private static boolean isNonTransientUnavailable(Throwable error) {
        Throwable cursor = error;
        for (int depth = 0; cursor != null && depth < 6; depth++) {
            String msg = cursor.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase();
                if (lower.contains("http 404") || lower.contains("not_found_error")
                        || lower.contains("model_not_found") || lower.contains("does not exist")) {
                    return true;
                }
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    @Override
    public String queryInstruction() {
        return queryInstruction;
    }

    @Override
    public String modelName() {
        return modelName;
    }

    @Override
    public int dimensions() {
        return dimensions;
    }
}
