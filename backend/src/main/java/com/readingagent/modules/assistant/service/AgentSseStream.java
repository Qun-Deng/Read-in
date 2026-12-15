package com.readingagent.modules.assistant.service;

import com.readingagent.common.exception.BusinessException;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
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
    private final SseEmitter emitter;
    private final String label;
    private final AtomicBoolean terminal = new AtomicBoolean();
    private final AtomicBoolean turnClaimed = new AtomicBoolean();
    private final CompletableFuture<Throwable> aborted = new CompletableFuture<>();
    private final AtomicReference<Disposable> subscription = new AtomicReference<>();

    public AgentSseStream(SseEmitter emitter, String label, Runnable onFinished) {
        this.emitter = emitter;
        this.label = label;
        var released = new AtomicBoolean();
        Runnable release = () -> {
            if (onFinished != null && released.compareAndSet(false, true)) onFinished.run();
        };
        emitter.onCompletion(() -> close(false, release));
        emitter.onError(error -> close(false, release));
        emitter.onTimeout(() -> close(true, release));
    }

    private void close(boolean timeout, Runnable release) {
        try {
            if (timeout) {
                var error = new TimeoutException(label + " stream timed out");
                if (abort(error)) emitter.completeWithError(error);
            } else {
                abort(new CancellationException("Client disconnected"));
            }
        } finally {
            release.run();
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
        if (terminal.compareAndSet(false, true)) {
            sendRaw("done", response);
            dispose();
            emitter.complete();
        }
    }

    public void fail(Throwable exception) {
        if (!terminal.compareAndSet(false, true)) return;
        dispose();
        BusinessException business = map(exception);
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
            aborted.complete(error);
        } finally {
            dispose();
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
            abort(new CancellationException("Client disconnected"));
        }
    }

    private void dispose() {
        Disposable disposable = subscription.getAndSet(null);
        if (disposable != null && !disposable.isDisposed()) disposable.dispose();
    }

    private BusinessException map(Throwable exception) {
        if (exception instanceof BusinessException business) return business;
        if (exception instanceof TimeoutException) {
            return new BusinessException(504, "Language model request timed out");
        }
        log.error("{} stream failed: {}", label, exception.getClass().getSimpleName());
        return new BusinessException(500, label + " stream failed");
    }
}
