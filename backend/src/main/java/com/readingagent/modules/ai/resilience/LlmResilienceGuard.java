package com.readingagent.modules.ai.resilience;

import com.readingagent.common.exception.BusinessException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

/**
 * Production resilience and Micrometer/OpenTelemetry observation wrapper for upstream LLM
 * and embedding provider calls. Translates open-circuit rejections into 503 BusinessException.
 */
@Service
public class LlmResilienceGuard {
    public static final String LLM_CIRCUIT = "llm";
    public static final String EMBEDDING_CIRCUIT = "embedding";
    private static final String SERVICE_UNAVAILABLE_MESSAGE =
            "AI service is temporarily unavailable, please retry shortly";

    private final CircuitBreaker llmBreaker;
    private final CircuitBreaker embeddingBreaker;
    private final ObservationRegistry observationRegistry;

    public LlmResilienceGuard() {
        this(Optional.empty(), Optional.empty());
    }

    @Autowired
    public LlmResilienceGuard(
            Optional<CircuitBreakerRegistry> circuitBreakerRegistry,
            Optional<ObservationRegistry> observationRegistry) {
        CircuitBreakerRegistry registry = circuitBreakerRegistry == null ? null : circuitBreakerRegistry.orElse(null);
        this.llmBreaker = registry == null ? null : registry.circuitBreaker(LLM_CIRCUIT);
        this.embeddingBreaker = registry == null ? null : registry.circuitBreaker(EMBEDDING_CIRCUIT);
        this.observationRegistry = observationRegistry == null
                ? ObservationRegistry.NOOP
                : observationRegistry.orElse(ObservationRegistry.NOOP);
    }

    public <T> T executeLlm(String operation, Supplier<T> action) {
        return executeGuarded(llmBreaker, "readin.ai.llm", operation, action);
    }

    public <T> T executeEmbedding(String operation, Supplier<T> action) {
        return executeGuarded(embeddingBreaker, "readin.ai.embedding", operation, action);
    }

    public <T> Flux<T> executeLlmStream(String operation, Supplier<Flux<T>> streamSupplier) {
        if (llmBreaker == null) {
            return streamSupplier.get();
        }
        return Flux.defer(() -> {
            if (!llmBreaker.tryAcquirePermission()) {
                return Flux.error(new BusinessException(503, SERVICE_UNAVAILABLE_MESSAGE));
            }
            long startedAt = System.nanoTime();
            AtomicBoolean completed = new AtomicBoolean(false);
            Observation observation = Observation.createNotStarted("readin.ai.llm.stream", observationRegistry)
                    .lowCardinalityKeyValue("operation", safeOperation(operation))
                    .start();
            try {
                return streamSupplier.get()
                        .doOnComplete(() -> {
                            if (completed.compareAndSet(false, true)) {
                                llmBreaker.onSuccess(System.nanoTime() - startedAt, TimeUnit.NANOSECONDS);
                                observation.stop();
                            }
                        })
                        .doOnError(error -> {
                            if (completed.compareAndSet(false, true)) {
                                llmBreaker.onError(System.nanoTime() - startedAt, TimeUnit.NANOSECONDS, error);
                                observation.error(error);
                                observation.stop();
                            }
                        })
                        .doOnCancel(() -> {
                            if (completed.compareAndSet(false, true)) {
                                llmBreaker.releasePermission();
                                observation.stop();
                            }
                        });
            } catch (RuntimeException exception) {
                if (completed.compareAndSet(false, true)) {
                    llmBreaker.onError(System.nanoTime() - startedAt, TimeUnit.NANOSECONDS, exception);
                    observation.error(exception);
                    observation.stop();
                }
                return Flux.error(exception);
            }
        });
    }

    public Optional<CircuitBreaker.State> llmState() {
        return llmBreaker == null ? Optional.empty() : Optional.of(llmBreaker.getState());
    }

    public Optional<CircuitBreaker.State> embeddingState() {
        return embeddingBreaker == null ? Optional.empty() : Optional.of(embeddingBreaker.getState());
    }

    private <T> T executeGuarded(
            CircuitBreaker breaker,
            String observationName,
            String operation,
            Supplier<T> action) {
        Supplier<T> guarded = breaker == null
                ? action
                : () -> {
                    try {
                        return breaker.executeSupplier(action);
                    } catch (CallNotPermittedException openCircuit) {
                        throw new BusinessException(503, SERVICE_UNAVAILABLE_MESSAGE);
                    }
                };
        return Observation.createNotStarted(observationName, observationRegistry)
                .lowCardinalityKeyValue("operation", safeOperation(operation))
                .observe(guarded);
    }

    private static String safeOperation(String operation) {
        return operation == null || operation.isBlank() ? "unknown" : operation.trim();
    }
}
