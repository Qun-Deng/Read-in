package com.readingagent.modules.assistant.service;

import com.readingagent.common.exception.BusinessException;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;

/** Shared transport for the two agent endpoints. A closed socket is not a failed commit. */
public final class AgentSseStream {
    private static final Logger log = LoggerFactory.getLogger(AgentSseStream.class);
    public enum Stage { ADMISSION, HISTORY, EXECUTION, ANSWER, VALIDATION, COMMIT, REPLAY }

    private final long started = System.nanoTime();
    private final UUID requestId;
    private volatile Long sessionId;
    private volatile Long runId;
    private volatile Stage stage = Stage.ADMISSION;
    private final SseEmitter emitter;
    private final String label;
    private final Runnable onFinished;
    private final AtomicBoolean terminal = new AtomicBoolean();
    private final AtomicBoolean turnClaimed = new AtomicBoolean();
    private final CompletableFuture<Throwable> aborted = new CompletableFuture<>();
    private final AtomicReference<Disposable> subscription = new AtomicReference<>();

    public AgentSseStream(SseEmitter emitter, String label, UUID requestId, Long sessionId, Runnable onFinished) {
        this.requestId = requestId;
        this.sessionId = sessionId;
        this.emitter = emitter;
        this.label = label;
        this.onFinished = onFinished;
        emitter.onCompletion(this::disconnect);
        emitter.onError(error -> disconnect());
        emitter.onTimeout(() -> {
            var error = new TimeoutException(label + " stream timed out");
            if (abort(error)) emitter.completeWithError(error);
        });
    }

    public void bind(Long sessionId, Long runId) {
        this.sessionId = sessionId;
        this.runId = runId;
    }

    public void stage(Stage stage) {
        this.stage = stage;
    }

    private void report(String outcome, int code) {
        log.info("chain={} requestId={} sessionId={} runId={} stage={} outcome={} code={} elapsedMs={}",
                label, requestId, sessionId, runId, stage, outcome, code,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
    }

    private void disconnect() {
        abort(new CancellationException("Client disconnected"));
    }

    public void cancelRemotely() {
        if (!turnClaimed.get() && abort(new CancellationException("Turn cancelled"))) emitter.complete();
    }

    // Only the terminal CAS winner calls finish. Fast responses can complete before
    // MVC installs the servlet callbacks, so those callbacks cannot own the permit.
    private void finish() {
        try {
            dispose();
        } finally {
            if (onFinished != null) onFinished.run();
        }
    }

    // The servlet may have already closed while startTurn was in flight.
    public void onAbort(Consumer<Throwable> handler) {
        aborted.thenAccept(handler);
    }

    public boolean claimTurn() {
        return turnClaimed.compareAndSet(false, true);
    }

    public void send(String name, Object data) {
        if (!terminal.get()) sendRaw(name, data);
    }

    public void done(Object response) {
        // Both paths read a committed answer. Even successful send() is not a client ACK.
        report(stage == Stage.REPLAY ? "REPLAYED" : "COMMITTED", 200);
        if (terminal.compareAndSet(false, true)) {
            try {
                sendRaw("done", response);
            } finally {
                finish();
            }
            emitter.complete();
        }
    }

    public void fail(Throwable exception) {
        if (!terminal.compareAndSet(false, true)) return;
        finish();
        BusinessException business = map(exception);
        report(exception instanceof TimeoutException ? "MODEL_TIMEOUT"
                : business.getCode() == 504 ? "DEADLINE" : "ERROR", business.getCode());
        try {
            emitter.send(SseEmitter.event().name("error")
                    .data(Map.of("code", business.getCode(), "message", business.getMessage()),
                            MediaType.APPLICATION_JSON));
            emitter.complete();
        } catch (IOException | IllegalStateException sendFailure) {
            emitter.completeWithError(sendFailure);
        }
    }

    private boolean abort(Throwable error) {
        if (!terminal.compareAndSet(false, true)) return false;
        try {
            if (error instanceof TimeoutException) report("SERVLET_TIMEOUT", 504);
            else report("DISCONNECTED", 0);
            aborted.complete(error);
        } finally {
            finish();
        }
        return true;
    }

    public boolean cancelled() {
        return terminal.get();
    }

    public void subscription(Disposable disposable) {
        subscription.set(disposable);
        if (terminal.get()) dispose();
    }

    private void sendRaw(String name, Object data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException exception) {
            if (!abort(new CancellationException("Client disconnected"))) report("SEND_FAILED", 0);
        }
    }

    private void dispose() {
        Disposable disposable = subscription.getAndSet(null);
        if (disposable != null && !disposable.isDisposed()) disposable.dispose();
    }

    private BusinessException map(Throwable exception) {
        if (exception instanceof CancellationException) return new BusinessException(409,"本次问答已取消");
        if (exception instanceof BusinessException business) return business;
        if (exception instanceof TimeoutException) {
            return new BusinessException(504, "Language model request timed out");
        }
        log.error("{} stream failed: {}", label, exception.getClass().getSimpleName());
        return new BusinessException(500, label + " stream failed");
    }
}
