package com.readingagent.modules.ai.resilience;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.readingagent.common.exception.BusinessException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

class LlmResilienceGuardTest {

    private static CircuitBreakerRegistry smallWindowRegistry() {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowSize(4)
                .minimumNumberOfCalls(2)
                .failureRateThreshold(50f)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .ignoreExceptions(BusinessException.class)
                .build();
        return CircuitBreakerRegistry.of(config);
    }

    @Test
    void opensCircuitOnUpstreamFailuresAndTranslatesRejectionTo503() {
        LlmResilienceGuard guard = new LlmResilienceGuard(
                Optional.of(smallWindowRegistry()),
                Optional.of(ObservationRegistry.NOOP));

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> guard.executeLlm("test.fail", () -> {
                throw new IllegalStateException("upstream 502");
            })).isInstanceOf(IllegalStateException.class);
        }

        assertThat(guard.llmState()).contains(CircuitBreaker.State.OPEN);

        assertThatThrownBy(() -> guard.executeLlm("test.blocked", () -> "never"))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(503);

        assertThatThrownBy(() -> guard.executeLlmStream("test.stream.blocked", () -> Flux.just("x")).blockFirst())
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(503);
    }

    @Test
    void ignoresBusinessExceptionsWithoutTrippingCircuitBreaker() {
        LlmResilienceGuard guard = new LlmResilienceGuard(
                Optional.of(smallWindowRegistry()),
                Optional.of(ObservationRegistry.NOOP));

        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> guard.executeLlm("test.biz", () -> {
                throw new BusinessException(400, "invalid prompt");
            })).isInstanceOf(BusinessException.class);
        }

        assertThat(guard.llmState()).contains(CircuitBreaker.State.CLOSED);
        assertThat(guard.executeLlm("test.ok", () -> "ok")).isEqualTo("ok");
    }

    @Test
    void executesHealthyStreamAndRecordsCompletion() {
        LlmResilienceGuard guard = new LlmResilienceGuard(
                Optional.of(smallWindowRegistry()),
                Optional.of(ObservationRegistry.NOOP));

        var tokens = guard.executeLlmStream("test.stream", () -> Flux.just("a", "b", "c")).collectList().block();
        assertThat(tokens).containsExactly("a", "b", "c");
        assertThat(guard.llmState()).contains(CircuitBreaker.State.CLOSED);
    }
}
