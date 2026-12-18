package com.readingagent.modules.readingagent.service;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.common.security.AiRateLimiter.StreamPermit;
import java.util.function.Supplier;
import com.readingagent.modules.agent.graph.AgentTraceRecorder;
import com.readingagent.modules.agent.graph.StepTrace;
import com.readingagent.modules.assistant.service.AgentSseStream.Stage;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.ai.gateway.AiPhase;
import com.readingagent.modules.ai.gateway.AiUsageLedger;
import com.readingagent.modules.assistant.agent.CitationFilter;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.assistant.model.vo.AssistantCitationVO;
import com.readingagent.modules.assistant.service.AgentSseStream;
import com.readingagent.modules.assistant.service.AssistantSessionTitleService;
import com.readingagent.modules.memory.service.MemoryService;
import com.readingagent.modules.readingagent.context.SpoilerBoundary;
import com.readingagent.modules.readingagent.engine.ReadingAgentEngine;
import com.readingagent.modules.readingagent.model.ConfirmAgentProposalResponseVO;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ReadingAgentResponseVO;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import com.readingagent.modules.readingagent.task.TaskRouter;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Exceptions;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/**
 * Streams one unified ReadingAgent turn as server-sent events:
 * {@code meta -> step* -> context -> token* (with live CitationFilter) -> done}, or {@code error}.
 */
@Service
public class ReadingAgentStreamService {
    static final int HISTORY_MESSAGES = 6;
    private static final Logger log = LoggerFactory.getLogger(ReadingAgentStreamService.class);

    private record Replay(@JsonUnwrapped ReadingAgentResponseVO response,
                          Map<Integer, ConfirmAgentProposalResponseVO> actionReceipts) {}

    private final AgentConversationStore store;
    private final ReadingAgentEngine engine;
    private final Optional<MemoryService> memoryService;
    private final Optional<AgentTraceRecorder> traceRecorder;
    private final Optional<AssistantSessionTitleService> titleService;
    private final Optional<AiUsageLedger> usageLedger;
    private final Executor executor;
    private final long timeoutMs;
    private final java.util.concurrent.ConcurrentMap<Long,AgentSseStream> active =
            new java.util.concurrent.ConcurrentHashMap<>();

    @org.springframework.scheduling.annotation.Scheduled(fixedDelayString="${readingagent.heartbeat-ms:2000}",scheduler="leaseScheduler")
    public void heartbeat() {
        var snapshot = Map.copyOf(active);
        if (snapshot.isEmpty()) return;
        var renewed = store.renew(snapshot.keySet().toArray(Long[]::new));
        snapshot.forEach((id,stream)->{
            if (stream.cancelled()) active.remove(id,stream);
            else if (!renewed.contains(id)) stream.cancelRemotely();
        });
    }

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
            @Qualifier("readingAgentStreamExecutor") Executor executor,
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

    public SseEmitter start(long userId, ReadingAgentRequest request, ZoneId zone, Supplier<StreamPermit> admission) {
        SseEmitter emitter = new SseEmitter(timeoutMs);
        var answerId = new AtomicReference<Long>();
        // Admission itself needs a connection. Queue first, and close even if the servlet
        // disconnects while the shared limiter is acquiring its permit.
        var permit = new AtomicReference<StreamPermit>();
        var stream = new AgentSseStream(emitter, "Reading agent", request.requestId(), request.sessionId(), ()->{
            Long id=answerId.get();
            if (id!=null) active.remove(id);
            var held = permit.getAndSet(StreamPermit.noop());
            if (held != null) held.close();
        });
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        Runnable work = () -> UserContext.runAs(userId, () -> {
            try {
                if (stream.cancelled()) return;
                if (System.nanoTime() >= deadline) throw new TimeoutException();
                var acquired = admission.get();
                if (!permit.compareAndSet(null, acquired)) {
                    acquired.close();
                    return;
                }
                run(userId, request, zone, stream, deadline, answerId);
            } catch (Throwable error) {
                stream.fail(error);
            }
        });
        if (executor instanceof ThreadPoolExecutor pool) stream.onAbort(error -> pool.remove(work));
        try {
            executor.execute(work);
        } catch (RejectedExecutionException busy) {
            stream.fail(new BusinessException(429, "当前问答较多，请稍后再试。"));
        } catch (RuntimeException error) {
            stream.fail(error);
        }
        return emitter;
    }

    private void run(long userId, ReadingAgentRequest request, ZoneId zone, AgentSseStream stream, long deadline,
                     AtomicReference<Long> answerId) {
        if (stream.cancelled()) return;
        ResolvedScope scope;
        AgentConversationStore.Turn turn;
        try {
            scope = engine.resolveScope(userId, request, zone);
            if (stream.cancelled()) return;
            if (System.nanoTime() >= deadline) throw new TimeoutException();
            turn = store.startTurn(scope, request);
        } catch (Throwable exception) {
            stream.fail(exception);
            return;
        }

        stream.bind(turn.sessionId(), null);
        stream.send("meta", Map.of(
                "sessionId", turn.sessionId(),
                "requestId", turn.requestId(),
                "scopeLevel", scope.level().name(),
                "spoilerGuard", scope.spoilerGuard()));

        if (turn.replayResponse() != null) {
            var usage = turn.replayResponse().usage();
            stream.bind(turn.sessionId(), usage == null ? null : usage.runId());
            stream.stage(Stage.REPLAY);
            stream.done(turn.actionReceipts().isEmpty() ? turn.replayResponse()
                    : new Replay(turn.replayResponse(), turn.actionReceipts()));
            return;
        }
        long runStart = System.nanoTime();
        Long runId = traceRecorder
                .map(recorder -> recorder.startRun(
                        userId, turn.sessionId(), turn.requestId(), "READING_AGENT", scope.level().name()))
                .orElse(null);
        stream.bind(turn.sessionId(), runId);

        AiCallContext.Snapshot runContext = new AiCallContext.Snapshot(
                runId, turn.sessionId(), turn.requestId(), "READING_AGENT", AiPhase.OTHER);

        var current = new AtomicReference<ReadingAgentEngine.ExecutionResult>();
        var stop = Sinks.empty();
        stream.onAbort(error -> {
            boolean settle = stream.claimTurn();
            stop.tryEmitEmpty();
            if (settle) {
                // Planning may still be blocked. Do not wait for its worker or occupy the lease scheduler.
                Thread.startVirtualThread(() -> UserContext.runAs(userId, () -> AiCallContext.runWith(runContext,
                        () -> failTurn(userId, turn, scope, runId, runStart, current.get(), error))));
            }
        });
        answerId.set(turn.answerId());
        active.put(turn.answerId(),stream);
        if (stream.cancelled()) active.remove(turn.answerId(),stream);
        AiCallContext.runWith(runContext, () -> {
            var steps = new ConcurrentLinkedQueue<StepTrace>();
            try {
                if (stream.cancelled()) return;
                stream.stage(Stage.HISTORY);
                List<HistoryMessage> history = request.readingLink() == null
                        ? store.history(scope, turn.sessionId(), turn.questionId(), HISTORY_MESSAGES) : List.of();
                stream.stage(Stage.EXECUTION);
                ReadingAgentEngine.ExecutionResult execution = engine.execute(
                        scope,
                        turn.sessionId(),
                        request,
                        history,
                        turn.questionId(),
                        turn.reply(),
                        step -> {
                            if (stream.cancelled()) return;
                            steps.add(step);
                            if (isUserFacingStep(step.nodeName())) {
                                stream.send("step", Map.of(
                                        "node", step.nodeName(),
                                        "label", stepLabel(step.nodeName()),
                                        "summary", step.summary(),
                                        "durationMs", step.durationMs()));
                            }
                        }, stream::cancelled, deadline);
                current.set(execution);
                recordSteps(runId, userId, steps);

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
                if (request.readingLink() != null) context.put("linkStep", request.readingLink().step());
                stream.send("context", context);

                if (stream.cancelled()) return;
                if ("UNAVAILABLE".equals(execution.entityOutcome())) {
                    throw new BusinessException(502, "暂时无法完成原文回查，请稍后重试。");
                }

                stream.stage(Stage.ANSWER);
                StringBuilder raw = new StringBuilder();
                StringBuilder pending = new StringBuilder();
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new TimeoutException();
                var timeout = Mono.delay(Duration.ofNanos(remaining)).then(Mono.error(new TimeoutException()));
                // Pull a bounded window on the delivery worker. A slow servlet or JDBC commit must
                // never block a Reactor callback; the stop signal wakes even a silent publisher.
                // Materialize before bridging to a blocking iterator: its error path otherwise
                // discards already queued tokens when an upstream validation error follows them.
                try (var signals = execution.tokenStream()
                        .takeUntilOther(Mono.firstWithSignal(stop.asMono(), timeout)).materialize().toStream(16)) {
                    var iterator = signals.iterator();
                    while (!stream.cancelled() && iterator.hasNext()) {
                        var signal = iterator.next();
                        if (stream.cancelled() || signal.isOnComplete()) break;
                        if (signal.isOnError()) throw signal.getThrowable();
                        String token = signal.get();
                        raw.append(token);
                        pending.append(token);
                        String safe = CitationFilter.drainCompleteText(allowedEvidence, pending);
                        if (!safe.isEmpty()) stream.send("token", Map.of("text", safe));
                    }
                }
                recordSteps(runId, userId, steps);
                if (stream.cancelled()) return;
                String tail = CitationFilter.flushPending(allowedEvidence, pending);
                if (!tail.isEmpty()) stream.send("token", Map.of("text", tail));
                if (System.nanoTime() >= deadline) throw new TimeoutException();
                if (stream.claimCompletion()) {
                    AiCallContext.runWith(taskContext, () -> finish(userId, scope, turn, request.question(),
                            execution, allowedEvidence, raw.toString(), runId, runStart, stream));
                }
            } catch (Throwable failure) {
                Throwable exception = Exceptions.unwrap(failure);
                recordSteps(runId, userId, steps);
                if (stream.claimCompletion()) {
                    failTurn(userId, turn, scope, runId, runStart, current.get(), exception);
                    stream.fail(exception);
                }
            }
        });
    }

    private void recordSteps(Long runId, long userId, ConcurrentLinkedQueue<StepTrace> steps) {
        for (StepTrace step; (step = steps.poll()) != null;) {
            if (traceRecorder.isPresent()) traceRecorder.get().recordStep(runId, userId, step);
        }
    }

    private void failTurn(long userId, AgentConversationStore.Turn turn, ResolvedScope scope, Long runId,
                          long runStart, ReadingAgentEngine.ExecutionResult execution, Throwable error) {
        boolean cancelled = error instanceof CancellationException;
        String reason = cancelled ? "Client disconnected"
                : execution != null && "UNAVAILABLE".equals(execution.entityOutcome()) ? "ENTITY_LOOKUP_UNAVAILABLE"
                : error instanceof BusinessException business ? "BusinessException:" + business.getCode()
                : error.getClass().getSimpleName();
        try {
            if (!store.fail(userId, turn, reason)) return;
            String status = cancelled ? "CANCELLED" : "FAILED";
            if (execution == null) {
                traceRecorder.ifPresent(recorder -> recorder.finishRun(runId, userId, scope.level().name(),
                        status, 0, 0, 0, elapsedMs(runStart), reason));
            } else {
                finishTrace(runId, userId, execution, status, elapsedMs(runStart), reason);
            }
        } catch (RuntimeException persistenceError) {
            log.warn("Deferred settlement of run {}: {}", runId, persistenceError.getClass().getSimpleName());
        }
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
            AgentSseStream stream) {
        CitationFilter.Result filtered;
        try {
            stream.stage(Stage.VALIDATION);
            filtered = CitationFilter.apply(raw, allowedEvidence);
            if (filtered.text().isBlank()) {
                throw new BusinessException(502, "模型没有返回可展示的内容，请缩小问题范围后重试。");
            }
            var actions = execution.registry().actions();
            long durationMs = elapsedMs(runStart);
            ReadingAgentResponseVO.TurnUsage turnUsage = resolveTurnUsage(userId, runId, execution.task(), durationMs);
            stream.stage(Stage.COMMIT);
            store.complete(userId, turn, filtered.text(), filtered.cited(), actions, turnUsage, execution.pending());
            finishTrace(runId, userId, execution, "COMPLETED", elapsedMs(runStart), null);
            log.info("Agent usage runId={} task={} costStatus={}", runId, execution.task(),
                    execution.task() == TaskRouter.Task.DIRECT_STATS || execution.task() == TaskRouter.Task.MEMORY_RECALL ? "ZERO_CALLS"
                            : turnUsage == null || turnUsage.costUsd() == null ? "UNKNOWN" : "PRICED");

            stream.done(new ReadingAgentResponseVO(
                    turn.sessionId(),
                    turn.requestId(),
                    scope.level().name(),
                    scope.spoilerGuard(),
                    filtered.text(),
                    filtered.cited().stream().map(AssistantCitationVO::from).toList(),
                    actions,
                    turnUsage, execution.pending() == null ? List.of() : execution.pending().choices()));
        } catch (Throwable error) {
            failTurn(userId, turn, scope, runId, runStart, execution, error);
            stream.fail(error);
            return;
        }
        // Background job submission cannot undo a committed answer.
        try {
            if (!ReadingAgentEngine.crossSessionMemoryAllowed(scope) || scope.level() == ScopeLevel.SELECTION
                    || execution.task() == TaskRouter.Task.DIRECT_STATS || execution.task() == TaskRouter.Task.HISTORY_UNAVAILABLE
                    || execution.task() == TaskRouter.Task.MEMORY_RECALL
                    || execution.task() == TaskRouter.Task.ENTITY_RECALL
                    || execution.task() == TaskRouter.Task.RESUME_READING
                    || execution.task() == TaskRouter.Task.LINKED_READING) return;
            if (execution.comparisonOutcome() != null && !"COMPLETE".equals(execution.comparisonOutcome())) return;
            String original = turn.reply() == null ? question : turn.reply().question();
            if ("LIBRARY".equals(turn.sessionScope())) {
                titleService.ifPresent(service -> service.scheduleAutoTitle(
                        userId, turn.sessionId(), original, filtered.text()));
            }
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
        } catch (RuntimeException exception) {
            log.warn("Post-answer work skipped for run {}: {}", runId, exception.getClass().getSimpleName());
        }
    }

    private ReadingAgentResponseVO.TurnUsage resolveTurnUsage(
            long userId, Long runId, TaskRouter.Task task, long durationMs) {
        if (task == TaskRouter.Task.DIRECT_STATS || task == TaskRouter.Task.MEMORY_RECALL) {
            return new ReadingAgentResponseVO.TurnUsage(
                    runId, task == TaskRouter.Task.MEMORY_RECALL ? "memory-recall" : "direct-stats",
                    0, 0, 0, BigDecimal.ZERO, durationMs, false);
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
        return !nodeName.startsWith("plan:") && !nodeName.startsWith("claim:")
                && !nodeName.startsWith("fact:") && !nodeName.startsWith("compare:")
                && !ReadingAgentEngine.NODE_RESOLVE_SCOPE.equals(nodeName)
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
}
