package com.readingagent.modules.ai.gateway;

import com.readingagent.common.security.UserContext;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Thread-bound invocation context carrying run/session correlation, task kind, and semantic phase
 * into the AI Gateway without polluting Spring AI's {@code ChatModel} or {@code ChatClient} signatures.
 */
public final class AiCallContext {
    public static final String DEFAULT_TASK_KIND = "GENERAL";

    public record Snapshot(
            Long runId,
            Long sessionId,
            UUID requestId,
            String taskKind,
            AiPhase phase,
            TurnAllowance allowance) {

        public Snapshot(Long runId, Long sessionId, UUID requestId, String taskKind, AiPhase phase) {
            this(runId, sessionId, requestId, taskKind, phase, null);
        }

        public Snapshot withAllowance(TurnAllowance value) {
            return new Snapshot(runId, sessionId, requestId, taskKind, phase, value);
        }

        public Snapshot {
            taskKind = (taskKind == null || taskKind.isBlank()) ? DEFAULT_TASK_KIND : taskKind.trim();
            phase = phase == null ? AiPhase.OTHER : phase;
        }

        public static Snapshot empty() {
            return new Snapshot(null, null, null, DEFAULT_TASK_KIND, AiPhase.OTHER);
        }

        public Snapshot withRun(Long newRunId, Long newSessionId, UUID newRequestId) {
            return new Snapshot(newRunId, newSessionId, newRequestId, taskKind, phase, allowance);
        }

        public Snapshot withTaskKind(String newTaskKind) {
            return new Snapshot(runId, sessionId, requestId, newTaskKind, phase, allowance);
        }

        public Snapshot withPhase(AiPhase newPhase) {
            return new Snapshot(runId, sessionId, requestId, taskKind, newPhase, allowance);
        }

        public Snapshot withTaskAndPhase(String newTaskKind, AiPhase newPhase) {
            return new Snapshot(runId, sessionId, requestId, newTaskKind, newPhase, allowance);
        }
    }

    private static final ThreadLocal<Snapshot> CURRENT = new ThreadLocal<>();

    private AiCallContext() {
    }

    public static Snapshot current() {
        Snapshot snapshot = CURRENT.get();
        return snapshot == null ? Snapshot.empty() : snapshot;
    }

    public static Snapshot currentOrNull() {
        return CURRENT.get();
    }

    public static void set(Snapshot snapshot) {
        if (snapshot == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(snapshot);
        }
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static void runWith(Snapshot snapshot, Runnable task) {
        Snapshot previous = CURRENT.get();
        set(snapshot);
        try {
            task.run();
        } finally {
            set(previous);
        }
    }

    public static <T> T callWith(Snapshot snapshot, Supplier<T> task) {
        Snapshot previous = CURRENT.get();
        set(snapshot);
        try {
            return task.get();
        } finally {
            set(previous);
        }
    }

    public static void runInPhase(AiPhase phase, Runnable task) {
        runWith(current().withPhase(phase), task);
    }

    public static <T> T callInPhase(AiPhase phase, Supplier<T> task) {
        return callWith(current().withPhase(phase), task);
    }

    public static <T> T callInTask(String taskKind, AiPhase phase, Supplier<T> task) {
        return callWith(current().withTaskAndPhase(taskKind, phase), task);
    }

    public static void runInTask(String taskKind, AiPhase phase, Runnable task) {
        runWith(current().withTaskAndPhase(taskKind, phase), task);
    }

    /**
     * Captures both {@link UserContext} and {@link AiCallContext} for propagation across
     * async thread pools or virtual threads.
     */
    public static Runnable wrap(Runnable runnable) {
        Long capturedUserId = UserContext.getUserId();
        Snapshot capturedContext = CURRENT.get();
        return () -> UserContext.runAs(capturedUserId, () -> runWith(capturedContext, runnable));
    }

    public static <T> Supplier<T> wrap(Supplier<T> supplier) {
        Long capturedUserId = UserContext.getUserId();
        Snapshot capturedContext = CURRENT.get();
        return () -> UserContext.callAs(capturedUserId, () -> callWith(capturedContext, supplier));
    }
}
