package com.readingagent.modules.assistant.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.graph.AgentTraceRecorder;
import com.readingagent.modules.assistant.agent.AssistantAnswerGenerator;
import com.readingagent.modules.assistant.agent.AssistantSkill;
import com.readingagent.modules.assistant.agent.CitationFilter;
import com.readingagent.modules.assistant.model.AssistantContext;
import com.readingagent.modules.assistant.model.AssistantMode;
import com.readingagent.modules.assistant.model.AssistantQuestionRequest;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.assistant.model.vo.AssistantActionVO;
import com.readingagent.modules.assistant.model.vo.AssistantAnswerVO;
import com.readingagent.modules.assistant.model.vo.AssistantCitationVO;
import com.readingagent.modules.memory.service.MemoryService;
import com.readingagent.modules.plan.model.dto.CreateReplanProposalRequest;
import com.readingagent.modules.plan.replan.PlanReplanService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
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
 * Legacy compatibility SSE service for {@code POST /api/assistant/stream}.
 * Both the reader companion drawer and the global assistant page now route through the unified
 * {@code POST /api/agent/stream} ({@code ReadingAgentStreamService}); this service is retained
 * strictly for backwards compatibility with existing API callers.
 */
@Service
public class AssistantStreamService {
    static final int HISTORY_MESSAGES = 6;
    private static final Logger log = LoggerFactory.getLogger(AssistantStreamService.class);

    private final AssistantConversationStore store;
    private final AssistantSkill skill;
    private final AssistantAnswerGenerator generator;
    private final PlanReplanService replans;
    private final Optional<MemoryService> memoryService;
    private final Optional<AgentTraceRecorder> traceRecorder;
    private final Optional<AssistantSessionTitleService> titleService;
    private final Executor executor;
    private final long timeoutMs;

    public AssistantStreamService(
            AssistantConversationStore store,
            AssistantSkill skill,
            AssistantAnswerGenerator generator,
            PlanReplanService replans,
            Executor executor,
            long timeoutMs) {
        this(store, skill, generator, replans, Optional.empty(), Optional.empty(), Optional.empty(), executor, timeoutMs);
    }

    @Autowired
    public AssistantStreamService(
            AssistantConversationStore store,
            AssistantSkill skill,
            AssistantAnswerGenerator generator,
            PlanReplanService replans,
            Optional<MemoryService> memoryService,
            Optional<AgentTraceRecorder> traceRecorder,
            Optional<AssistantSessionTitleService> titleService,
            @Qualifier("chatStreamExecutor") Executor executor,
            @Value("${chat.stream.timeout-ms:90000}") long timeoutMs) {
        this.store = store;
        this.skill = skill;
        this.generator = generator;
        this.replans = replans;
        this.memoryService = memoryService == null ? Optional.empty() : memoryService;
        this.traceRecorder = traceRecorder == null ? Optional.empty() : traceRecorder;
        this.titleService = titleService == null ? Optional.empty() : titleService;
        this.executor = executor;
        this.timeoutMs = timeoutMs;
    }

    public SseEmitter start(long userId, AssistantQuestionRequest request, ZoneId zone) {
        return start(userId, request, zone, () -> {});
    }

    public SseEmitter start(long userId, AssistantQuestionRequest request, ZoneId zone, Runnable onFinished) {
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
        executor.execute(() -> asUser(userId, () -> run(userId, request, zone, stream)));
        return emitter;
    }

    private void run(long userId, AssistantQuestionRequest request, ZoneId zone, Stream stream) {
        AssistantConversationStore.Turn turn;
        try {
            turn = store.startTurn(userId, request.sessionId(), request.requestId(), request.question());
        } catch (Throwable exception) {
            stream.fail(exception);
            return;
        }
        stream.send("meta", Map.of("sessionId", turn.sessionId(), "requestId", turn.requestId()));
        if (turn.answer() != null) {
            var answer = turn.answer();
            stream.done(new AssistantAnswerVO(turn.sessionId(), turn.requestId(), answer.content(),
                    answer.citations(), answer.actions()));
            return;
        }
        if (!"PENDING".equals(turn.answerStatus()) || turn.questionId() == null) {
            stream.fail(new BusinessException(409, "This question is already being answered"));
            return;
        }

        long runStart = System.nanoTime();
        AssistantMode requestedMode = request.mode() == null ? AssistantMode.AUTO : request.mode();
        Long runId = traceRecorder
                .map(recorder -> recorder.startRun(
                        userId, turn.sessionId(), turn.requestId(), "ASSISTANT", requestedMode.name()))
                .orElse(null);

        try {
            List<HistoryMessage> history = store.history(userId, turn.sessionId(), turn.questionId(), HISTORY_MESSAGES);
            AssistantSkill.Gathered gathered = skill.gather(
                    userId,
                    turn.sessionId(),
                    request.question(),
                    history,
                    zone,
                    requestedMode,
                    step -> {
                        traceRecorder.ifPresent(recorder -> recorder.recordStep(runId, userId, step));
                        stream.send("step", Map.of(
                                "node", step.nodeName(),
                                "label", stepLabel(step.nodeName()),
                                "summary", step.summary(),
                                "durationMs", step.durationMs()));
                    });

            List<String> facts = new ArrayList<>(gathered.context().facts());
            List<AssistantActionVO> actions = new ArrayList<>();
            if (gathered.proposeReplan()) {
                proposeReplan(turn, facts, actions);
            }
            AssistantContext base = gathered.context();
            AssistantContext context = new AssistantContext(
                    base.evidence(),
                    List.copyOf(facts),
                    base.profileReference(),
                    base.profileGuidance(),
                    base.rollingSummary(),
                    base.episodicMemories(),
                    gathered.mode());

            stream.send("context", Map.of(
                    "toolCalls", gathered.toolCalls(),
                    "evidence", context.evidence().size(),
                    "mode", gathered.mode().name(),
                    "modeLabel", gathered.mode().displayLabel(),
                    "reflectionRounds", gathered.reflectionRounds()));

            if (stream.cancelled()) {
                store.fail(userId, turn, "Client disconnected");
                finishTrace(runId, userId, gathered, "CANCELLED", elapsedMs(runStart), "Client disconnected");
                return;
            }

            StringBuilder raw = new StringBuilder();
            StringBuilder pending = new StringBuilder();
            Disposable subscription = generator.stream(request.question(), history, context)
                    .timeout(Duration.ofMillis(timeoutMs))
                    .filter(token -> token != null && !token.isEmpty())
                    .subscribe(
                            token -> {
                                raw.append(token);
                                pending.append(token);
                                String safe = CitationFilter.drainCompleteText(context.evidence(), pending);
                                if (!safe.isEmpty()) {
                                    stream.send("token", Map.of("text", safe));
                                }
                            },
                            error -> asUser(userId, () -> {
                                store.fail(userId, turn, error.getClass().getSimpleName());
                                finishTrace(runId, userId, gathered, "FAILED", elapsedMs(runStart),
                                        error.getClass().getSimpleName());
                                stream.fail(error);
                            }),
                            () -> asUser(userId, () -> {
                                String tail = CitationFilter.flushPending(context.evidence(), pending);
                                if (!tail.isEmpty()) {
                                    stream.send("token", Map.of("text", tail));
                                }
                                finish(userId, turn, request.question(), context, raw.toString(),
                                        actions, gathered, runId, runStart, stream);
                            }));
            stream.subscription(subscription);
        } catch (Throwable exception) {
            store.fail(userId, turn, exception.getClass().getSimpleName());
            traceRecorder.ifPresent(recorder -> recorder.finishRun(
                    runId, userId, requestedMode.name(), "FAILED", 0, 0, 0,
                    elapsedMs(runStart), exception.getClass().getSimpleName()));
            stream.fail(exception);
        }
    }

    private void proposeReplan(AssistantConversationStore.Turn turn, List<String> facts, List<AssistantActionVO> actions) {
        UUID proposalRequest = UUID.nameUUIDFromBytes(
                ("assistant-replan:" + turn.requestId()).getBytes(StandardCharsets.UTF_8));
        try {
            var proposal = replans.createManual(new CreateReplanProposalRequest(proposalRequest));
            actions.add(new AssistantActionVO(AssistantActionVO.PLAN_PROPOSAL, proposal.id(), proposal.explanation()));
            facts.add("已生成一份阅读计划调整建议，等待读者确认：" + (proposal.explanation() == null ? "" : proposal.explanation()));
        } catch (BusinessException exception) {
            facts.add("无法生成阅读计划调整建议：" + exception.getMessage());
        }
    }

    private void finish(
            long userId,
            AssistantConversationStore.Turn turn,
            String question,
            AssistantContext context,
            String raw,
            List<AssistantActionVO> actions,
            AssistantSkill.Gathered gathered,
            Long runId,
            long runStart,
            Stream stream) {
        if (stream.cancelled()) {
            store.fail(userId, turn, "Client disconnected");
            finishTrace(runId, userId, gathered, "CANCELLED", elapsedMs(runStart), "Client disconnected");
            return;
        }
        try {
            CitationFilter.Result filtered = CitationFilter.apply(raw, context.evidence());
            if (filtered.text().isBlank()) {
                throw new BusinessException(502, "The assistant returned an empty answer");
            }
            store.complete(userId, turn, filtered.text(), filtered.cited(), actions);
            finishTrace(runId, userId, gathered, "COMPLETED", elapsedMs(runStart), null);
            stream.done(new AssistantAnswerVO(turn.sessionId(), turn.requestId(), filtered.text(),
                    filtered.cited().stream().map(AssistantCitationVO::from).toList(), actions));
            titleService.ifPresent(service -> service.scheduleAutoTitle(
                    userId, turn.sessionId(), question, filtered.text()));
            memoryService.ifPresent(service -> {
                List<Long> bookIds = context.evidence().stream()
                        .map(EvidenceItem::bookId)
                        .filter(id -> id != null && id > 0)
                        .distinct()
                        .toList();
                List<String> bookTitles = context.evidence().stream()
                        .map(EvidenceItem::bookTitle)
                        .filter(title -> title != null && !title.isBlank())
                        .distinct()
                        .toList();
                service.scheduleConsolidation(userId, turn.sessionId(), HISTORY_MESSAGES,
                        question, filtered.text(), bookIds, bookTitles);
            });
        } catch (Throwable exception) {
            store.fail(userId, turn, exception.getClass().getSimpleName());
            finishTrace(runId, userId, gathered, "FAILED", elapsedMs(runStart), exception.getClass().getSimpleName());
            stream.fail(exception);
        }
    }

    private void finishTrace(
            Long runId,
            long userId,
            AssistantSkill.Gathered gathered,
            String status,
            long durationMs,
            String errorMessage) {
        traceRecorder.ifPresent(recorder -> recorder.finishRun(
                runId,
                userId,
                gathered.mode().name(),
                status,
                gathered.toolCalls(),
                gathered.reflectionRounds(),
                gathered.context().evidence().size(),
                durationMs,
                errorMessage));
    }

    private static String stepLabel(String nodeName) {
        return switch (nodeName) {
            case AssistantSkill.NODE_LOAD_MEMORY_PROFILE -> "加载画像与记忆";
            case AssistantSkill.NODE_PLAN_AND_ROUTE -> "意图路由与规划";
            case AssistantSkill.NODE_EXECUTE_TOOLS -> "并行检索书架";
            case AssistantSkill.NODE_REFLECT_AND_REFINE -> "反思证据覆盖";
            case AssistantSkill.NODE_FINALIZE_CONTEXT -> "整理引用上下文";
            default -> nodeName;
        };
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private static void asUser(long userId, Runnable action) {
        UserContext.setUserId(userId);
        try {
            action.run();
        } finally {
            UserContext.clear();
        }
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

        void done(AssistantAnswerVO answer) {
            if (terminal.compareAndSet(false, true)) {
                sendRaw("done", answer);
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
            emitter.completeWithError(new TimeoutException("Assistant stream timed out"));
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
            log.error("Assistant stream failed: {}", exception.getClass().getSimpleName());
            return new BusinessException(500, "Assistant stream failed");
        }
    }
}
