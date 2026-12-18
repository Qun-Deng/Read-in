package com.readingagent.modules.assistant.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiCallContext;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import reactor.core.Exceptions;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/** One bounded worker owns preparation, token delivery and settlement, including on abort. */
public final class LegacyStreamDelivery {
    private final AgentSseStream stream;
    private final long deadline;
    private boolean committing;

    private LegacyStreamDelivery(AgentSseStream stream, long timeoutMs) {
        this.stream = stream;
        this.deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
    }

    public static void submit(Executor executor, Long userId, AgentSseStream stream, long timeoutMs,
                              Consumer<LegacyStreamDelivery> task) {
        var delivery = new LegacyStreamDelivery(stream, timeoutMs);
        var context = AiCallContext.currentOrNull();
        Runnable work = () -> UserContext.runAs(userId, () -> AiCallContext.runWith(context, () -> {
            try {
                delivery.checkActive();
                task.accept(delivery);
            } catch (Throwable error) {
                stream.fail(delivery.failure(error));
            }
        }));
        if (executor instanceof ThreadPoolExecutor pool) stream.onAbort(error -> pool.remove(work));
        try {
            executor.execute(work);
        } catch (RejectedExecutionException busy) {
            stream.fail(new BusinessException(429, "Too many active chat requests"));
        } catch (RuntimeException error) {
            stream.fail(error);
        }
    }

    public Throwable failure(Throwable error) {
        var abort = committing ? null : stream.abortCause();
        return abort != null ? abort : Exceptions.unwrap(error);
    }

    public void checkActive() {
        if (stream.cancelled()) throw new CancellationException();
        if (deadline - System.nanoTime() <= 0) throw Exceptions.propagate(new TimeoutException());
    }

    public void beginCommit() {
        checkActive();
        if (!stream.claimCompletion()) throw new CancellationException();
        committing = true;
    }

    public void consume(Flux<String> tokens, Consumer<String> deliver) {
        var stop = Sinks.empty();
        stream.onAbort(error -> stop.tryEmitEmpty());
        checkActive();
        var timeout = Mono.delay(Duration.ofNanos(Math.max(0, deadline - System.nanoTime())))
                .then(Mono.error(new TimeoutException()));
        // Materialize errors so a length-stop after the final delta cannot discard queued text
        // or look like normal completion. The stop signal also wakes a silent publisher.
        try (var signals = tokens.takeUntilOther(Mono.firstWithSignal(stop.asMono(), timeout))
                .materialize().toStream(16)) {
            var iterator = signals.iterator();
            while (iterator.hasNext()) {
                checkActive();
                var signal = iterator.next();
                if (signal.isOnError()) throw Exceptions.propagate(signal.getThrowable());
                if (signal.isOnComplete()) break;
                String token = signal.get();
                if (token != null && !token.isEmpty()) deliver.accept(token);
            }
        }
        checkActive();
    }
}
