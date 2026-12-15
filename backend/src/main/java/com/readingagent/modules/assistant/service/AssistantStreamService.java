package com.readingagent.modules.assistant.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.graph.AgentTraceRecorder;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.assistant.service.AgentSseStream.Stage;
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
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.BaseSubscriber;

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
        SseEmitter emitter = new SseEmitter(timeoutMs);
        var stream = new AgentSseStream(emitter, "Assistant", request.requestId(), request.sessionId(), onFinished);
        executor.execute(() -> UserContext.runAs(userId, () -> run(userId, request, zone, stream)));
        return emitter;
    }

    private void run(long userId, AssistantQuestionRequest request, ZoneId zone, AgentSseStream stream) {
        if (stream.cancelled()) return;
        AssistantConversationStore.Turn turn;
        try {
            turn = store.startTurn(userId, request.sessionId(), request.requestId(), request.question());
        } catch (Throwable exception) {
            stream.fail(exception);
            return;
        }
        stream.bind(turn.sessionId(), null);
        stream.send("meta", Map.of("sessionId", turn.sessionId(), "requestId", turn.requestId()));
        if (turn.answer() != null) {
            stream.stage(Stage.REPLAY);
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
        stream.bind(turn.sessionId(), runId);

        var runContext = AiCallContext.current().withRun(runId, turn.sessionId(), turn.requestId());
        var current = new AtomicReference<AssistantSkill.Gathered>();
        Consumer<Throwable> failure = error -> {
            if (!stream.claimTurn()) return;
            settleFailure(userId, turn, requestedMode, current.get(), runId, runStart, error);
            stream.fail(error);
        };
        stream.onAbort(failure);
        try {
            if (stream.cancelled()) return;
            stream.stage(Stage.HISTORY);
            List<HistoryMessage> history = store.history(userId, turn.sessionId(), turn.questionId(), HISTORY_MESSAGES);
            stream.stage(Stage.EXECUTION);
            AssistantSkill.Gathered gathered = AiCallContext.callWith(runContext, () -> skill.gather(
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
                    }));

            current.set(gathered);
            if (stream.cancelled()) return;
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

            if (stream.cancelled()) return;
            stream.stage(Stage.ANSWER);
            StringBuilder raw = new StringBuilder();
            StringBuilder pending = new StringBuilder();
            var subscriber = new BaseSubscriber<String>() {
                @Override
                protected void hookOnNext(String token) {
                    raw.append(token);
                    String safe = CitationFilter.drainCompleteText(context.evidence(), pending.append(token));
                    if (!safe.isEmpty()) stream.send("token", Map.of("text", safe));
                }

                @Override
                protected void hookOnError(Throwable error) {
                    failure.accept(error);
                }

                @Override
                protected void hookOnComplete() {
                    UserContext.runAs(userId, () -> AiCallContext.runWith(runContext, () -> {
                        String tail = CitationFilter.flushPending(context.evidence(), pending);
                        if (!tail.isEmpty()) stream.send("token", Map.of("text", tail));
                        if (stream.claimTurn()) {
                            finish(userId, turn, request.question(), context, raw.toString(),
                                    actions, gathered, runId, runStart, stream);
                        }
                    }));
                }
            };
            stream.subscription(subscriber);
            if (!stream.cancelled()) {
                AiCallContext.runWith(runContext, () -> generator.stream(request.question(), history, context)
                        .timeout(Duration.ofMillis(timeoutMs))
                        .filter(token -> !token.isEmpty())
                        .subscribe(subscriber));
            }
        } catch (Throwable exception) {
            failure.accept(exception);
        }
    }

    private void settleFailure(long userId, AssistantConversationStore.Turn turn, AssistantMode mode,
            AssistantSkill.Gathered gathered, Long runId, long start, Throwable error) {
        boolean cancelled = error instanceof CancellationException;
        String reason = cancelled ? "Client disconnected" : error.getClass().getSimpleName();
        String status = cancelled ? "CANCELLED" : "FAILED";
        try {
            store.fail(userId, turn, reason);
            if (gathered == null) {
                traceRecorder.ifPresent(recorder -> recorder.finishRun(runId, userId, mode.name(),
                        status, 0, 0, 0, elapsedMs(start), reason));
            } else {
                finishTrace(runId, userId, gathered, status, elapsedMs(start), reason);
            }
        } catch (RuntimeException exception) {
            log.warn("Cannot settle assistant run {}: {}", runId, exception.getClass().getSimpleName());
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
            AgentSseStream stream) {
        CitationFilter.Result filtered;
        try {
            stream.stage(Stage.VALIDATION);
            filtered = CitationFilter.apply(raw, context.evidence());
            if (filtered.text().isBlank()) {
                throw new BusinessException(502, "The assistant returned an empty answer");
            }
            stream.stage(Stage.COMMIT);
            store.complete(userId, turn, filtered.text(), filtered.cited(), actions);
        } catch (Throwable exception) {
            settleFailure(userId, turn, gathered.mode(), gathered, runId, runStart, exception);
            stream.fail(exception);
            return;
        }
        finishTrace(runId, userId, gathered, "COMPLETED", elapsedMs(runStart), null);
        stream.done(new AssistantAnswerVO(turn.sessionId(), turn.requestId(), filtered.text(),
                filtered.cited().stream().map(AssistantCitationVO::from).toList(), actions));
        try {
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
        } catch (RuntimeException exception) {
            log.warn("Post-answer work skipped for assistant run {}: {}", runId, exception.getClass().getSimpleName());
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
}
