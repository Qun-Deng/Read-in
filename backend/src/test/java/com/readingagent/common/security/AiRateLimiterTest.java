package com.readingagent.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.readingagent.common.exception.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class AiRateLimiterTest {

    @Test
    void enforcesSlidingWindowPerUserAndRecoversAfterWindowExpires() {
        MutableClock clock = new MutableClock();
        AiRateLimiter limiter = new AiRateLimiter(true, 2, 3, clock);

        limiter.checkRequest(1L);
        limiter.checkRequest(1L);
        assertThatThrownBy(() -> limiter.checkRequest(1L))
                .isInstanceOfSatisfying(BusinessException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(429));

        // User 2 has an independent bucket.
        limiter.checkRequest(2L);

        // Advancing past 60s evicts expired timestamps.
        clock.advanceMillis(61_000L);
        limiter.checkRequest(1L);
    }

    @Test
    void enforcesConcurrentStreamCapAndReleasesIdempotently() {
        AiRateLimiter limiter = new AiRateLimiter(true, 20, 2, new MutableClock());

        AiRateLimiter.StreamPermit p1 = limiter.acquireStream(10L);
        AiRateLimiter.StreamPermit p2 = limiter.acquireStream(10L);
        assertThat(limiter.activeStreams(10L)).isEqualTo(2);

        assertThatThrownBy(() -> limiter.acquireStream(10L))
                .isInstanceOfSatisfying(BusinessException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(429));

        p1.close();
        p1.close(); // idempotent close must not double-decrement
        assertThat(limiter.activeStreams(10L)).isEqualTo(1);

        AiRateLimiter.StreamPermit p3 = limiter.acquireStream(10L);
        assertThat(limiter.activeStreams(10L)).isEqualTo(2);
        p2.close();
        p3.close();
        assertThat(limiter.activeStreams(10L)).isZero();
    }

    private static final class MutableClock extends Clock {
        private Instant instant = Instant.parse("2026-12-10T00:00:00Z");

        void advanceMillis(long millis) {
            instant = instant.plusMillis(millis);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
