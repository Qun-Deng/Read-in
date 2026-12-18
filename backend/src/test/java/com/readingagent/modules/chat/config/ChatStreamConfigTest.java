package com.readingagent.modules.chat.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.readingagent.modules.assistant.service.AgentSseStream;
import com.readingagent.modules.assistant.service.LegacyStreamDelivery;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.Flux;

class ChatStreamConfigTest {
    @Test
    void silentModelOccupiesTheWorkerUntilAbortAndQueuedDisconnectFreesItsSlot() throws Exception {
        try (var pool = new ChatStreamConfig().chatStreamExecutor(1, 1)) {
            var subscribed = new CountDownLatch(1);
            var demand = new AtomicLong();
            var finished = new AtomicInteger();
            var started = new AtomicInteger();
            var active = stream(finished);
            var queued = stream(finished);
            var rejected = stream(finished);
            try {
                LegacyStreamDelivery.submit(pool, 1L, active, 5000, delivery ->
                        delivery.consume(Flux.<String>never().doOnRequest(n -> {
                            demand.set(n);
                            subscribed.countDown();
                        }), token -> {}));
                assertThat(subscribed.await(2, TimeUnit.SECONDS)).isTrue();
                assertThat(demand.get()).isBetween(1L, 16L);
                LegacyStreamDelivery.submit(pool, 2L, queued, 5000, delivery -> started.incrementAndGet());
                assertThat(pool.getQueue()).hasSize(1);
                LegacyStreamDelivery.submit(pool, 3L, rejected, 5000, delivery -> started.incrementAndGet());
                assertThat(rejected.cancelled()).isTrue();
                assertThat(finished.get()).isOne();
                queued.cancelRemotely();
                assertThat(pool.getQueue()).isEmpty();
            } finally {
                active.cancelRemotely();
            }
            pool.submit(() -> {}).get(2, TimeUnit.SECONDS);
            assertThat(started.get()).isZero();
            assertThat(finished.get()).isEqualTo(3);
        }
    }

    private static AgentSseStream stream(AtomicInteger finished) {
        return new AgentSseStream(new SseEmitter(), "test", UUID.randomUUID(), null, finished::incrementAndGet);
    }

    @Test
    void acceptsTwoHundredSimultaneousTurnsButBoundsTheBacklog() throws Exception {
        try (var context = new AnnotationConfigApplicationContext(ChatStreamConfig.class)) {
            var executor = context.getBean("readingAgentStreamExecutor", ThreadPoolExecutor.class);
            var release = new CountDownLatch(1);
            var completed = new CountDownLatch(200);
            try {
                for (int i = 0; i < 200; i++) {
                    executor.execute(() -> {
                        try {
                            release.await();
                            completed.countDown();
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    });
                }
                assertThat(executor.getQueue()).isNotEmpty();
                int remaining = executor.getQueue().remainingCapacity();
                assertThat(remaining).isLessThan(1000);
                for (int i = 0; i < remaining; i++) executor.execute(() -> {});
                assertThatThrownBy(() -> executor.execute(() -> {})).isInstanceOf(RejectedExecutionException.class);
            } finally {
                release.countDown();
            }
            assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        }
    }
}
