package com.readingagent.modules.ai.resilience;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.ai.routing.UserAiModelRouter;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

/**
 * Production resilience and Micrometer/OpenTelemetry observation wrapper for upstream LLM
 * and embedding provider calls. Supports both global and per-provider circuit breakers and
 * translates open-circuit rejections into 503 BusinessException.
 */
@Service
public class LlmResilienceGuard {
    public static final String LLM_CIRCUIT = "llm";
    public static final String EMBEDDING_CIRCUIT = "embedding";
    private static final String SERVICE_UNAVAILABLE_MESSAGE =
            "AI service is temporarily unavailable, please retry shortly";

    private final CircuitBreakerRegistry registry;
    private final CircuitBreaker llmBreaker;
    private final CircuitBreaker embeddingBreaker;
    private final ConcurrentHashMap<String, CircuitBreaker> providerBreakers = new ConcurrentHashMap<>();
    private final ObservationRegistry observationRegistry;

    public LlmResilienceGuard() {
        this(Optional.empty(), Optional.empty());
    }

    @Autowired
    public LlmResilienceGuard(
            Optional<CircuitBreakerRegistry> circuitBreakerRegistry,
            Optional<ObservationRegistry> observationRegistry) {
        this.registry = circuitBreakerRegistry == null ? null : circuitBreakerRegistry.orElse(null);
        this.llmBreaker = registry == null ? null : registry.circuitBreaker(LLM_CIRCUIT,
                registry.getConfiguration(LLM_CIRCUIT).orElseGet(registry::getDefaultConfig));
        this.embeddingBreaker = registry == null ? null : registry.circuitBreaker(EMBEDDING_CIRCUIT);
        this.observationRegistry = observationRegistry == null
                ? ObservationRegistry.NOOP
                : observationRegistry.orElse(ObservationRegistry.NOOP);
    }

    public <T> T executeLlm(String operation, Supplier<T> action) {
        return executeGuarded(llmBreaker, "readin.ai.llm", operation, action);
    }

    public <T> T executeLlmForProvider(String provider, String operation, Supplier<T> action) {
        return executeLlmForProvider(provider, false, operation, action);
    }

    public <T> T executeLlmForProvider(String provider, boolean byok, String operation, Supplier<T> action) {
        return executeGuarded(byok ? null : breakerForProvider(provider), "readin.ai.llm", operation, action);
    }

    public <T> T executeEmbedding(String operation, Supplier<T> action) {
        return executeGuarded(embeddingBreaker, "readin.ai.embedding", operation, action);
    }

    public <T> Flux<T> executeLlmStream(String operation, Supplier<Flux<T>> streamSupplier) {
        return executeGuardedStream(llmBreaker, operation, streamSupplier);
    }

    public <T> Flux<T> executeLlmStreamForProvider(String provider, String operation, Supplier<Flux<T>> streamSupplier) {
        return executeLlmStreamForProvider(provider, false, operation, streamSupplier);
    }

    public <T> Flux<T> executeLlmStreamForProvider(
            String provider, boolean byok, String operation, Supplier<Flux<T>> streamSupplier) {
        return executeGuardedStream(byok ? null : breakerForProvider(provider), operation, streamSupplier);
    }

    public Optional<CircuitBreaker.State> llmState() {
        return llmBreaker == null ? Optional.empty() : Optional.of(llmBreaker.getState());
    }

    public Optional<CircuitBreaker.State> providerState(String provider) {
        CircuitBreaker breaker = breakerForProvider(provider);
        return breaker == null ? Optional.empty() : Optional.of(breaker.getState());
    }

    public Map<String, String> allProviderStates() {
        Map<String, String> states = new LinkedHashMap<>();
        if (llmBreaker != null) {
            states.put(LLM_CIRCUIT, llmBreaker.getState().name());
        }
        if (embeddingBreaker != null) {
            states.put(EMBEDDING_CIRCUIT, embeddingBreaker.getState().name());
        }
        providerBreakers.forEach((name, breaker) -> states.put("llm:" + name, breaker.getState().name()));
        return Map.copyOf(states);
    }

    public Optional<CircuitBreaker.State> embeddingState() {
        return embeddingBreaker == null ? Optional.empty() : Optional.of(embeddingBreaker.getState());
    }

    public boolean isCircuitOpenForProvider(String provider) {
        CircuitBreaker breaker = breakerForProvider(provider);
        return breaker != null && breaker.getState() == CircuitBreaker.State.OPEN;
    }

    private CircuitBreaker breakerForProvider(String provider) {
        if (registry == null) {
            return null;
        }
        if (provider == null || provider.isBlank() || LLM_CIRCUIT.equalsIgnoreCase(provider.trim())) {
            return llmBreaker;
        }
        String key = provider.trim().toLowerCase(Locale.ROOT);
        if (UserAiModelRouter.USER_DEEPSEEK_PROVIDER.equals(key)) return null;
        // Boot binds instances.llm on the breaker, not necessarily as a named configuration.
        return providerBreakers.computeIfAbsent(key, name ->
                registry.circuitBreaker("llm:" + name, llmBreaker.getCircuitBreakerConfig()));
    }

    private <T> Flux<T> executeGuardedStream(
            CircuitBreaker breaker,
            String operation,
            Supplier<Flux<T>> streamSupplier) {
        return Flux.defer(() -> {
            if (breaker != null && !breaker.tryAcquirePermission()) {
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
                                if (breaker != null) breaker.onSuccess(System.nanoTime() - startedAt, TimeUnit.NANOSECONDS);
                                observation.stop();
                            }
                        })
                        .doOnError(error -> {
                            if (completed.compareAndSet(false, true)) {
                                if (breaker != null) breaker.onError(System.nanoTime() - startedAt, TimeUnit.NANOSECONDS, error);
                                observation.error(error);
                                observation.stop();
                            }
                        })
                        .doOnCancel(() -> {
                            if (completed.compareAndSet(false, true)) {
                                if (breaker != null) breaker.releasePermission();
                                observation.stop();
                            }
                        });
            } catch (RuntimeException exception) {
                if (completed.compareAndSet(false, true)) {
                    if (breaker != null) breaker.onError(System.nanoTime() - startedAt, TimeUnit.NANOSECONDS, exception);
                    observation.error(exception);
                    observation.stop();
                }
                return Flux.error(exception);
            }
        });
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
