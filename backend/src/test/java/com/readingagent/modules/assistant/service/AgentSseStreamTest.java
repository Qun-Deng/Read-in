package com.readingagent.modules.assistant.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.readingagent.common.exception.BusinessException;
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
    void reportsDeadlineWithoutExceptionMessage(CapturedOutput output) {
        var stream = new AgentSseStream(mock(SseEmitter.class), "Reading agent", UUID.randomUUID(), 5L, null);
        stream.stage(AgentSseStream.Stage.EXECUTION);
        stream.fail(new BusinessException(504, "private input"));
        assertThat(output.getOut()).contains("stage=EXECUTION outcome=DEADLINE code=504")
                .doesNotContain("private input");
    }
}
