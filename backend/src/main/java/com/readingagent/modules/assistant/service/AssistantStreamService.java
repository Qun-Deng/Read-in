package com.readingagent.modules.assistant.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.assistant.agent.AssistantAnswerGenerator;
import com.readingagent.modules.assistant.agent.AssistantSkill;
import com.readingagent.modules.assistant.agent.CitationFilter;
import com.readingagent.modules.assistant.model.AssistantContext;
import com.readingagent.modules.assistant.model.AssistantQuestionRequest;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.assistant.model.vo.AssistantActionVO;
import com.readingagent.modules.assistant.model.vo.AssistantAnswerVO;
import com.readingagent.modules.assistant.model.vo.AssistantCitationVO;
import com.readingagent.modules.memory.service.MemoryService;
import com.readingagent.modules.plan.model.dto.CreateReplanProposalRequest;
import com.readingagent.modules.plan.replan.PlanReplanService;
import com.readingagent.modules.profile.advisor.UserProfileAdvisor;
import com.readingagent.modules.profile.advisor.UserProfileContext;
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
 * Streams one 伴读助手 turn as server-sent events:
 * meta → context (what was looked up) → token* → done, or error at any point.
 */
@Service
public class AssistantStreamService {
    static final int HISTORY_MESSAGES = 6;
    private static final Logger log = LoggerFactory.getLogger(AssistantStreamService.class);

    private final AssistantConversationStore store;
    private final AssistantSkill skill;
    private final AssistantAnswerGenerator generator;
    private final PlanReplanService replans;
    private final Optional<UserProfileAdvisor> profileAdvisor;
    private final Optional<MemoryService> memoryService;
    private final Executor executor;
    private final long timeoutMs;

    public AssistantStreamService(
            AssistantConversationStore store,
            AssistantSkill skill,
            AssistantAnswerGenerator generator,
            PlanReplanService replans,
            Executor executor,
            long timeoutMs) {
        this(store, skill, generator, replans, Optional.empty(), Optional.empty(), executor, timeoutMs);
    }

    @Autowired
    public AssistantStreamService(
            AssistantConversationStore store,
            AssistantSkill skill,
            AssistantAnswerGenerator generator,
            PlanReplanService replans,
            Optional<UserProfileAdvisor> profileAdvisor,
            Optional<MemoryService> memoryService,
            @Qualifier("chatStreamExecutor") Executor executor,
            @Value("${chat.stream.timeout-ms:90000}") long timeoutMs) {
        this.store = store;
        this.skill = skill;
        this.generator = generator;
        this.replans = replans;
        this.profileAdvisor = profileAdvisor == null ? Optional.empty() : profileAdvisor;
        this.memoryService = memoryService == null ? Optional.empty() : memoryService;
        this.executor = executor;
        this.timeoutMs = timeoutMs;
    }

    public SseEmitter start(long userId, AssistantQuestionRequest request, ZoneId zone) {
        SseEmitter emitter = new SseEmitter(timeoutMs);
        Stream stream = new Stream(emitter);
        emitter.onCompletion(stream::cancel);
        emitter.onTimeout(stream::timeout);
        emitter.onError(exception -> stream.cancel());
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
        try {
            List<HistoryMessage> history = store.history(userId, turn.sessionId(), turn.questionId(), HISTORY_MESSAGES);
            AssistantSkill.Gathered gathered = skill.gather(request.question(), history, zone);
            List<String> facts = new ArrayList<>(gathered.context().facts());
            List<AssistantActionVO> actions = new ArrayList<>();
            if (gathered.proposeReplan()) {
                proposeReplan(turn, facts, actions);
            }
            UserProfileContext profileContext = loadProfileSafe();
            String profileRef = profileContext != null && !profileContext.includedFacets().isEmpty()
                    ? profileContext.referenceData() : null;
            String profileGuidance = profileRef != null ? profileContext.systemGuidance() : null;
            MemoryService.MemorySnapshot memory = memoryService
                    .map(service -> service.loadForTurn(userId, turn.sessionId(), request.question()))
                    .orElse(MemoryService.MemorySnapshot.empty());
            AssistantContext context = new AssistantContext(
                    gathered.context().evidence(),
                    List.copyOf(facts),
                    profileRef,
                    profileGuidance,
                    memory.rollingSummary(),
                    memory.episodicMemories());
            stream.send("context", Map.of("toolCalls", gathered.toolCalls(), "evidence", context.evidence().size()));
            if (stream.cancelled()) {
                store.fail(userId, turn, "Client disconnected");
                return;
            }
            StringBuilder raw = new StringBuilder();
            Disposable subscription = generator.stream(request.question(), history, context)
                    .timeout(Duration.ofMillis(timeoutMs))
                    .filter(token -> token != null && !token.isEmpty())
                    .subscribe(
                            token -> {
                                raw.append(token);
                                stream.send("token", Map.of("text", token));
                            },
                            error -> asUser(userId, () -> {
                                store.fail(userId, turn, error.getClass().getSimpleName());
                                stream.fail(error);
                            }),
                            () -> asUser(userId, () -> finish(userId, turn, request.question(), context, raw.toString(), actions, stream)));
            stream.subscription(subscription);
        } catch (Throwable exception) {
            store.fail(userId, turn, exception.getClass().getSimpleName());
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

    private UserProfileContext loadProfileSafe() {
        if (profileAdvisor.isEmpty()) {
            return null;
        }
        try {
            return profileAdvisor.get().advise();
        } catch (RuntimeException exception) {
            log.warn("Unable to load reader profile for assistant: {}", exception.getMessage());
            return null;
        }
    }

    private void finish(long userId, AssistantConversationStore.Turn turn, String question, AssistantContext context,
                        String raw, List<AssistantActionVO> actions, Stream stream) {
        if (stream.cancelled()) {
            store.fail(userId, turn, "Client disconnected");
            return;
        }
        try {
            CitationFilter.Result filtered = CitationFilter.apply(raw, context.evidence());
            if (filtered.text().isBlank()) {
                throw new BusinessException(502, "The assistant returned an empty answer");
            }
            store.complete(userId, turn, filtered.text(), filtered.cited(), actions);
            stream.done(new AssistantAnswerVO(turn.sessionId(), turn.requestId(), filtered.text(),
                    filtered.cited().stream().map(AssistantCitationVO::from).toList(), actions));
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
            stream.fail(exception);
        }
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
