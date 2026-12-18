package com.readingagent.modules.assistant.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.AiRateLimiter;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@ExtendWith(OutputCaptureExtension.class)
class AgentSseStreamTest {
    @Test
    void earlyErrorsAndSuccessReleasePermitsBeforeServletCallbacksAreInstalled() {
        var limiter = new AiRateLimiter(true, 20, 3);
        // A fast worker can finish before MVC initializes the emitter. Reproduce the
        // three rejected discovery requests followed by a valid request, without sleeps.
        for (int code : new int[] {400, 409, 400, 200}) {
            var permit = limiter.acquireStream(7L);
            var stream = new AgentSseStream(new SseEmitter(), "Reading agent", UUID.randomUUID(), null, permit::close);
            if (code == 200) stream.done("answer");
            else stream.fail(new BusinessException(code, "invalid context"));
        }
        try (var first = limiter.acquireStream(7L);
             var second = limiter.acquireStream(7L);
             var third = limiter.acquireStream(7L)) {
            assertThatThrownBy(() -> limiter.acquireStream(7L))
                    .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(429));
        }
    }

    @Test
    void lateServletCompletionCannotReleaseAnAlreadyFinishedStreamTwice() {
        var emitter = mock(SseEmitter.class);
        var releases = new AtomicInteger();
        var stream = new AgentSseStream(emitter, "Assistant", UUID.randomUUID(), null, releases::incrementAndGet);
        var completion = ArgumentCaptor.forClass(Runnable.class);
        verify(emitter).onCompletion(completion.capture());
        stream.done("answer");
        assertThat(releases.get()).isOne();
        completion.getValue().run();
        assertThat(releases.get()).isOne();
    }

    @Test
    void timeoutDuringClaimedCommitClosesTransportOnlyAndReleasesOnce(CapturedOutput output) {
        var emitter = mock(SseEmitter.class);
        var releases = new AtomicInteger();
        var id = UUID.randomUUID();
        var stream = new AgentSseStream(emitter, "Reading agent", id, null, releases::incrementAndGet);
        stream.bind(21L, 34L);
        stream.stage(AgentSseStream.Stage.COMMIT);
        assertThat(stream.claimTurn()).isTrue();
        var timeout = ArgumentCaptor.forClass(Runnable.class);
        var completion = ArgumentCaptor.forClass(Runnable.class);
        verify(emitter).onTimeout(timeout.capture());
        verify(emitter).onCompletion(completion.capture());
        timeout.getValue().run();
        completion.getValue().run();
        var observed = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        stream.onAbort(observed::set);
        assertThat(observed.get()).isInstanceOf(TimeoutException.class);
        assertThat(stream.claimTurn()).isFalse();
        stream.done("private answer");
        assertThat(releases.get()).isOne();
        assertThat(output.getOut()).contains("requestId=" + id, "sessionId=21 runId=34 stage=COMMIT",
                "outcome=SERVLET_TIMEOUT", "outcome=COMMITTED", "elapsedMs=").doesNotContain("private answer");
    }

    @Test
    void remoteCancellationCannotBecomeAnEmptySuccess() {
        var emitter = mock(SseEmitter.class);
        var releases = new AtomicInteger();
        var stream = new AgentSseStream(emitter, "Reading agent", UUID.randomUUID(), null, releases::incrementAndGet);
        var settlements = new AtomicInteger();
        stream.onAbort(error -> {
            if (stream.claimTurn()) settlements.incrementAndGet();
        });
        stream.cancelRemotely();
        assertThat(stream.claimCompletion()).isFalse();
        stream.cancelRemotely();
        assertThat(settlements.get()).isOne();
        assertThat(releases.get()).isOne();
        verify(emitter).complete();
    }

    @Test
    void unexpectedErrorsRetainFramesButNeverMessagesOrCauses(CapturedOutput output) {
        var id = UUID.randomUUID();
        var error = new IllegalStateException("secret question", new RuntimeException("secret key"));
        error.addSuppressed(new RuntimeException("secret prompt"));
        var stream = new AgentSseStream(mock(SseEmitter.class), "Reading agent", id, 7L, null);
        stream.fail(error);
        assertThat(output.getAll()).contains("requestId=" + id, "IllegalStateException",
                "AgentSseStreamTest.unexpectedErrors", "code=500")
                .doesNotContain("secret question", "secret key", "secret prompt");
    }

    @Test
    void reportsDeadlineWithoutExceptionMessage(CapturedOutput output) {
        var stream = new AgentSseStream(mock(SseEmitter.class), "Reading agent", UUID.randomUUID(), 5L, null);
        stream.stage(AgentSseStream.Stage.EXECUTION);
        stream.fail(new BusinessException(504, "private input"));
        assertThat(output.getOut()).contains("stage=EXECUTION outcome=DEADLINE code=504")
                .doesNotContain("private input");
    }
}
