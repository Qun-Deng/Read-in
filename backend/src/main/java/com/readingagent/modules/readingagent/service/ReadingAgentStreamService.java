package com.readingagent.modules.readingagent.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.graph.AgentTraceRecorder;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.ai.gateway.AiPhase;
import com.readingagent.modules.ai.gateway.AiUsageLedger;
import com.readingagent.modules.assistant.agent.CitationFilter;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.assistant.model.vo.AssistantCitationVO;
import com.readingagent.modules.assistant.service.AssistantSessionTitleService;
import com.readingagent.modules.memory.service.MemoryService;
import com.readingagent.modules.readingagent.context.SpoilerBoundary;
import com.readingagent.modules.readingagent.engine.ReadingAgentEngine;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ReadingAgentResponseVO;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import com.readingagent.modules.readingagent.task.TaskRouter;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;

/**
 * Streams one unified ReadingAgent turn as server-sent events:
 * {@code meta -> step* -> context -> token* (with live CitationFilter) -> done}, or {@code error}.
 */
@Service
public class ReadingAgentStreamService {
    static final int HISTORY_MESSAGES = 6;
    private static final Logger log = LoggerFactory.getLogger(ReadingAgentStreamService.class);

    private final AgentConversationStore store;
    private final ReadingAgentEngine engine;
    private final Optional<MemoryService> memoryService;
    private final Optional<AgentTraceRecorder> traceRecorder;
    private final Optional<AssistantSessionTitleService> titleService;
    private final Optional<AiUsageLedger> usageLedger;
    private final Executor executor;
    private final long timeoutMs;

    public ReadingAgentStreamService(
            AgentConversationStore store,
            ReadingAgentEngine engine,
            Optional<MemoryService> memoryService,
            Optional<AgentTraceRecorder> traceRecorder,
            Optional<AssistantSessionTitleService> titleService,
            Executor executor,
            long timeoutMs) {
        this(store, engine, memoryService, traceRecorder, titleService, Optional.empty(), executor, timeoutMs);
    }

    @Autowired
    public ReadingAgentStreamService(
            AgentConversationStore store,
            ReadingAgentEngine engine,
            Optional<MemoryService> memoryService,
            Optional<AgentTraceRecorder> traceRecorder,
            Optional<AssistantSessionTitleService> titleService,
            Optional<AiUsageLedger> usageLedger,
            @Qualifier("chatStreamExecutor") Executor executor,
            @Value("${chat.stream.timeout-ms:90000}") long timeoutMs) {
        this.store = store;
        this.engine = engine;
        this.memoryService = memoryService == null ? Optional.empty() : memoryService;
        this.traceRecorder = traceRecorder == null ? Optional.empty() : traceRecorder;
        this.titleService = titleService == null ? Optional.empty() : titleService;
        this.usageLedger = usageLedger == null ? Optional.empty() : usageLedger;
        this.executor = executor;
        this.timeoutMs = timeoutMs;
    }

    public SseEmitter start(long userId, ReadingAgentRequest request, ZoneId zone, Runnable onFinished) {
        Runnable finishHook = onFinished == null ? () -> {} : onFinished;
        SseEmitter emitter = new SseEmitter(timeoutMs);
        Stream stream = new Stream(emitter);
        emitter.onCompletion(() -> {
            try {
                stream.cancel();
            } finally {
                finishHook.run();
            }
        });
        emitter.onTimeout(() -> {
            try {
                stream.timeout();
            } finally {
                finishHook.run();
            }
        });
        emitter.onError(exception -> {
            try {
                stream.cancel();
            } finally {
                finishHook.run();
            }
        });
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        executor.execute(() -> UserContext.runAs(userId, () -> run(userId, request, zone, stream, deadline)));
        return emitter;
    }

    private void run(long userId, ReadingAgentRequest request, ZoneId zone, Stream stream, long deadline) {
        ResolvedScope scope;
        AgentConversationStore.Turn turn;
        try {
            scope = engine.resolveScope(userId, request, zone);
            turn = store.startTurn(scope, request);
        } catch (Throwable exception) {
            stream.fail(exception);
            return;
        }

        stream.send("meta", Map.of(
                "sessionId", turn.sessionId(),
                "requestId", turn.requestId(),
                "scopeLevel", scope.level().name(),
                "spoilerGuard", scope.spoilerGuard()));

        if (turn.replayResponse() != null) {
            stream.done(turn.replayResponse());
            return;
        }
        long runStart = System.nanoTime();
        Long runId = traceRecorder
                .map(recorder -> recorder.startRun(
                        userId, turn.sessionId(), turn.requestId(), "READING_AGENT", scope.level().name()))
                .orElse(null);

        AiCallContext.Snapshot runContext = new AiCallContext.Snapshot(
                runId, turn.sessionId(), turn.requestId(), "READING_AGENT", AiPhase.OTHER);

        AiCallContext.runWith(runContext, () -> {
            try {
                List<HistoryMessage> history = store.history(scope, turn.sessionId(), turn.questionId(), HISTORY_MESSAGES);
                ReadingAgentEngine.ExecutionResult execution = engine.execute(
                        scope,
                        turn.sessionId(),
                        request,
                        history,
                        turn.questionId(),
                        turn.reply(),
                        step -> {
                            traceRecorder.ifPresent(recorder -> recorder.recordStep(runId, userId, step));
                            if (isUserFacingStep(step.nodeName())) {
                                stream.send("step", Map.of(
                                        "node", step.nodeName(),
                                        "label", stepLabel(step.nodeName()),
                                        "summary", step.summary(),
                                        "durationMs", step.durationMs()));
                            }
                        }, stream::cancelled, deadline);

                AiCallContext.Snapshot taskContext = runContext.withTaskKind(execution.task().name());

                long visibleCount = execution.registry().allEvidence().stream()
                        .filter(item -> SpoilerBoundary.allows(scope, item))
                        .count();
                // The registry may contain more candidates than fit in the final prompt.
                List<EvidenceItem> allowedEvidence = execution.envelope().hydratedEvidence().stream()
                        .filter(item -> SpoilerBoundary.allows(scope, item))
                        .toList();
                Map<String, Object> context = new LinkedHashMap<>(Map.of(
                        "task", execution.task().name(),
                        "scopeLevel", scope.level().name(),
                        "spoilerGuard", scope.spoilerGuard(),
                        "toolCalls", execution.toolCalls(),
                        "decisionRounds", execution.decisionRounds(),
                        "evidence", visibleCount,
                        "hydratedEvidence", execution.envelope().hydratedEvidence().size(),
                        "evidenceTokens", execution.envelope().estimatedEvidenceTokens()));
                if (execution.comparisonOutcome() != null) {
                    context.put("comparisonOutcome", execution.comparisonOutcome());
                }
                if (execution.entityOutcome() != null) context.put("entityOutcome", execution.entityOutcome());
                stream.send("context", context);

                if (stream.cancelled()) {
                    store.fail(userId, turn, "Client disconnected");
                    finishTrace(runId, userId, execution, "CANCELLED", elapsedMs(runStart), "Client disconnected");
                    return;
                }

                StringBuilder raw = new StringBuilder();
                StringBuilder pending = new StringBuilder();
                Disposable subscription = execution.tokenStream()
                        .timeout(Duration.ofMillis(timeoutMs))
                        .subscribe(
                                token -> {
                                    raw.append(token);
                                    pending.append(token);
                                    String safe = CitationFilter.drainCompleteText(allowedEvidence, pending);
                                    if (!safe.isEmpty()) {
                                        stream.send("token", Map.of("text", safe));
                                    }
                                },
                                error -> UserContext.runAs(userId, () -> AiCallContext.runWith(taskContext, () -> {
                                    store.fail(userId, turn, error.getClass().getSimpleName());
                                    finishTrace(runId, userId, execution, "FAILED", elapsedMs(runStart),
                                            error.getClass().getSimpleName());
                                    stream.fail(error);
                                })),
                                () -> UserContext.runAs(userId, () -> AiCallContext.runWith(taskContext, () -> {
                                    String tail = CitationFilter.flushPending(allowedEvidence, pending);
                                    if (!tail.isEmpty()) {
                                        stream.send("token", Map.of("text", tail));
                                    }
                                    finish(userId, scope, turn, request.question(), execution, allowedEvidence, raw.toString(),
                                            runId, runStart, stream);
                                })));
                stream.subscription(subscription);
            } catch (Throwable exception) {
                store.fail(userId, turn, exception.getClass().getSimpleName());
                traceRecorder.ifPresent(recorder -> recorder.finishRun(
                        runId, userId, scope.level().name(), exception instanceof CancellationException ? "CANCELLED" : "FAILED", 0, 0, 0,
                        elapsedMs(runStart), exception.getClass().getSimpleName()));
                stream.fail(exception);
            }
        });
    }

    private void finish(
            long userId,
            ResolvedScope scope,
            AgentConversationStore.Turn turn,
            String question,
            ReadingAgentEngine.ExecutionResult execution,
            List<EvidenceItem> allowedEvidence,
            String raw,
            Long runId,
            long runStart,
            Stream stream) {
        if (stream.cancelled()) {
            store.fail(userId, turn, "Client disconnected");
            finishTrace(runId, userId, execution, "CANCELLED", elapsedMs(runStart), "Client disconnected");
            return;
        }
        try {
            CitationFilter.Result filtered = CitationFilter.apply(raw, allowedEvidence);
            if (filtered.text().isBlank()) {
                throw new BusinessException(502, "The reading agent returned an empty answer");
            }
            var actions = execution.registry().actions();
            long durationMs = elapsedMs(runStart);
            ReadingAgentResponseVO.TurnUsage turnUsage = resolveTurnUsage(userId, runId, execution.task(), durationMs);
            store.complete(userId, turn, filtered.text(), filtered.cited(), actions, turnUsage, execution.pending());
            finishTrace(runId, userId, execution, "COMPLETED", durationMs, null);

            stream.done(new ReadingAgentResponseVO(
                    turn.sessionId(),
                    turn.requestId(),
                    scope.level().name(),
                    scope.spoilerGuard(),
                    filtered.text(),
                    filtered.cited().stream().map(AssistantCitationVO::from).toList(),
                    actions,
                    turnUsage, execution.pending() == null ? List.of() : execution.pending().choices()));

            if (execution.task() == TaskRouter.Task.DIRECT_STATS || execution.task() == TaskRouter.Task.HISTORY_UNAVAILABLE
                    || execution.task() == TaskRouter.Task.ENTITY_RECALL) return;
            if (execution.comparisonOutcome() != null && !"COMPLETE".equals(execution.comparisonOutcome())) return;
            String original = turn.reply() == null ? question : turn.reply().question();
            if ("LIBRARY".equals(turn.sessionScope())) {
                titleService.ifPresent(service -> service.scheduleAutoTitle(
                        userId, turn.sessionId(), original, filtered.text()));
            }
            if (scope.level() != ScopeLevel.SELECTION) {
                memoryService.ifPresent(service -> {
                    List<Long> bookIds = allowedEvidence.stream()
                            .map(EvidenceItem::bookId)
                            .filter(id -> id != null && id > 0)
                            .distinct()
                            .toList();
                    List<String> bookTitles = allowedEvidence.stream()
                            .map(EvidenceItem::bookTitle)
                            .filter(title -> title != null && !title.isBlank())
                            .distinct()
                            .toList();
                    service.scheduleConsolidation(userId, turn.sessionId(), HISTORY_MESSAGES,
                            original, filtered.text(), bookIds, bookTitles);
                });
            }
        } catch (Throwable exception) {
            store.fail(userId, turn, exception.getClass().getSimpleName());
            finishTrace(runId, userId, execution, "FAILED", elapsedMs(runStart), exception.getClass().getSimpleName());
            stream.fail(exception);
        }
    }

    private ReadingAgentResponseVO.TurnUsage resolveTurnUsage(
            long userId, Long runId, TaskRouter.Task task, long durationMs) {
        if (task == TaskRouter.Task.DIRECT_STATS) {
            return new ReadingAgentResponseVO.TurnUsage(
                    runId, "direct-stats", 0, 0, 0, BigDecimal.ZERO, durationMs, false);
        }
        if (runId == null || usageLedger.isEmpty()) {
            return null;
        }
        return usageLedger.get().summarizeRunQuick(userId, runId)
                .map(summary -> new ReadingAgentResponseVO.TurnUsage(
                        runId,
                        summary.model(),
                        summary.promptTokens(),
                        summary.completionTokens(),
                        summary.totalTokens(),
                        summary.totalCostUsd(),
                        durationMs,
                        summary.fallbackUsed()))
                .orElse(null);
    }

    private void finishTrace(
            Long runId,
            long userId,
            ReadingAgentEngine.ExecutionResult execution,
            String status,
            long durationMs,
            String errorMessage) {
        traceRecorder.ifPresent(recorder -> recorder.finishRun(
                runId,
                userId,
                execution.scope().level().name(),
                status,
                execution.toolCalls(),
                Math.max(0, execution.decisionRounds() - 1),
                execution.registry().evidenceCount(),
                durationMs,
                errorMessage));
    }

    private static boolean isUserFacingStep(String nodeName) {
        if (nodeName == null) {
            return false;
        }
        return !ReadingAgentEngine.NODE_RESOLVE_SCOPE.equals(nodeName)
                && !ReadingAgentEngine.NODE_HYDRATE_CONTEXT.equals(nodeName);
    }

    private static String stepLabel(String nodeName) {
        if (nodeName != null && nodeName.startsWith("tool:")) {
            return switch (nodeName.substring("tool:".length())) {
                case "search_passages" -> "检索原文";
                case "read_chapter" -> "翻阅章节";
                case "get_book_outline" -> "章节脉络";
                case "search_notes_and_reflections" -> "个人笔记";
                case "explore_knowledge_graph" -> "知识图谱";
                case "get_reading_state" -> "阅读进度";
                case "propose_note_or_reflection", "propose_graph_link", "propose_plan_adjustment" -> "生成建议";
                case "search_web" -> "联网搜索";
                case "search_web_background" -> "联网背景";
                default -> "辅助检索";
            };
        }
        return switch (nodeName) {
            case ReadingAgentEngine.NODE_RESOLVE_SCOPE -> "解析进度";
            case ReadingAgentEngine.NODE_TOOL_ROUND -> "检索协同";
            case ReadingAgentEngine.NODE_HYDRATE_CONTEXT -> "整理依据";
            default -> "辅助检索";
        };
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private static final class Stream {
        private final SseEmitter emitter;
        private final AtomicBoolean terminal = new AtomicBoolean();
        private final AtomicReference<Disposable> subscription = new AtomicReference<>();

        Stream(SseEmitter emitter) {
            this.emitter = emitter;
        }

        void send(String name, Object data) {
            if (!terminal.get()) {
                sendRaw(name, data);
            }
        }

        void done(ReadingAgentResponseVO response) {
            if (terminal.compareAndSet(false, true)) {
                sendRaw("done", response);
                dispose();
                emitter.complete();
            }
        }

        void fail(Throwable exception) {
            if (!terminal.compareAndSet(false, true)) {
                return;
            }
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

        void cancel() {
            if (terminal.compareAndSet(false, true)) {
                dispose();
            }
        }

        void timeout() {
            cancel();
            emitter.completeWithError(new TimeoutException("Reading agent stream timed out"));
        }

        boolean cancelled() {
            return terminal.get();
        }

        void subscription(Disposable disposable) {
            subscription.set(disposable);
            if (terminal.get()) {
                disposable.dispose();
            }
        }

        private void sendRaw(String name, Object data) {
            try {
                emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException exception) {
                cancel();
            }
        }

        private void dispose() {
            Disposable disposable = subscription.getAndSet(null);
            if (disposable != null && !disposable.isDisposed()) {
                disposable.dispose();
            }
        }

        private static BusinessException map(Throwable exception) {
            if (exception instanceof BusinessException business) {
                return business;
            }
            if (exception instanceof TimeoutException) {
                return new BusinessException(504, "Language model request timed out");
            }
            log.error("Reading agent stream failed: {}", exception.getClass().getSimpleName());
            return new BusinessException(500, "Reading agent stream failed");
        }
    }
}
