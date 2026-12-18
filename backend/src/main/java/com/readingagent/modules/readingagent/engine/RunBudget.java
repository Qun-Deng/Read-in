package com.readingagent.modules.readingagent.engine;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.readingagent.task.TaskRouter.Task;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Only the orchestrator reserves calls, before work is handed to parallel tools. */
final class RunBudget {
    private final BooleanSupplier cancelled;
    private final long deadline;
    private int remainingTools;
    private int remainingChat;
    private boolean recovered;

    RunBudget(Task task, int decisions, int tools, BooleanSupplier cancelled, long deadline) {
        this(task, decisions, tools, cancelled, deadline, false);
    }

    RunBudget(Task task, int decisions, int tools, BooleanSupplier cancelled, long deadline, boolean checkedAnswer) {
        this.cancelled = cancelled;
        this.deadline = deadline;
        remainingTools = switch (task) {
            case EXPLAIN_SELECTION, HISTORY_UNAVAILABLE, MEMORY_RECALL -> 0;
            case DIRECT_STATS -> 1;
            case ENTITY_RECALL, RESUME_READING -> Math.min(2, tools);
            case CROSS_BOOK_COMPARE -> Math.min(6, tools);
            case LINKED_READING -> Math.min(3, tools);
            case LEGACY -> tools;
        };
        remainingChat = switch (task) {
            case DIRECT_STATS, HISTORY_UNAVAILABLE, MEMORY_RECALL -> 0;
            case EXPLAIN_SELECTION, RESUME_READING -> 1;
            case ENTITY_RECALL, LINKED_READING -> Math.min(2, decisions);
            case CROSS_BOOK_COMPARE -> Math.min(2, decisions) + 1;
            // A checked turn needs both a draft and a review, not an unmetered recovery.
            // The independent gateway allowance still caps actual attempts including failover.
            case LEGACY -> decisions + (checkedAnswer ? 2 : 1);
        };
    }

    void checkActive() {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Reading agent cancelled");
        }
        if (System.nanoTime() - deadline >= 0) {
            throw new BusinessException(504, "Reading agent deadline exceeded");
        }
    }

    boolean canDecide() {
        return remainingChat > 1 && remainingTools > 0;
    }

    // Understanding and optional correction may never spend the answer and assessment slots.
    boolean canPlanReading() {
        checkActive();
        return remainingChat > 2 && remainingTools > 0 && available(3);
    }

    private boolean available(int calls) {
        var allowance = AiCallContext.current().allowance();
        return allowance == null || allowance.hasCalls(calls);
    }

    boolean canAnswerAndVerify() {
        checkActive();
        return remainingChat >= 2 && available(2);
    }

    boolean hasChatSlot() {
        checkActive();
        return remainingChat > 0 && available(1);
    }

    boolean canRecoverAnswer(boolean needsReview) {
        int required = needsReview ? 2 : 1;
        return !recovered && remainingChat >= required && available(required) && remainingNanos() > 5_000_000_000L;
    }

    synchronized boolean reserveRecovery(boolean needsReview) {
        if (!canRecoverAnswer(needsReview)) return false;
        reserveChat();
        recovered = true;
        return true;
    }

    // An identity check renders a verified quote directly, without a separate generation.
    boolean canAssessMore() {
        checkActive();
        return remainingChat > 0 && remainingTools > 0;
    }

    long remainingNanos() {
        checkActive();
        return Math.max(1, deadline - System.nanoTime());
    }

    int reserveTools(int requested) {
        checkActive();
        int reserved = Math.min(remainingTools, requested);
        remainingTools -= reserved;
        return reserved;
    }

    void reserveChat() {
        checkActive();
        if (remainingChat == 0) {
            throw new BusinessException(503, "Reading agent chat budget exhausted");
        }
        remainingChat--;
    }
}
