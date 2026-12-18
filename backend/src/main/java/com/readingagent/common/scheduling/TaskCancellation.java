package com.readingagent.common.scheduling;

import java.util.concurrent.CancellationException;

/** Cancellation must not become a successful fallback in a background job. */
public final class TaskCancellation {
    private TaskCancellation() {}

    public static void check() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Background task interrupted");
        }
    }

    public static void propagate(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof CancellationException cancelled) throw cancelled;
            if (cause instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        check();
    }
}
