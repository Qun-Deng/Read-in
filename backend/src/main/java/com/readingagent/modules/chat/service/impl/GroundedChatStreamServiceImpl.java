package com.readingagent.modules.chat.service.impl;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.chat.generation.StreamingAnswerGenerator;
import com.readingagent.modules.chat.model.dto.ChatQuestionRequest;
import com.readingagent.modules.chat.model.vo.ChatStreamError;
import com.readingagent.modules.chat.model.vo.ChatStreamMeta;
import com.readingagent.modules.chat.model.vo.GroundedAnswerVO;
import com.readingagent.modules.chat.service.ChatSessionService;
import com.readingagent.modules.chat.service.GroundedChatStreamService;
import com.readingagent.modules.rag.citation.CitationValidator;
import com.readingagent.modules.rag.citation.ValidatedAnswer;
import com.readingagent.modules.rag.context.ContextPacket;
import com.readingagent.modules.rag.context.ConversationMessage;
import com.readingagent.modules.rag.context.RagContextBuilder;
import com.readingagent.modules.chat.model.vo.ChatCitationVO;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

@Service
public class GroundedChatStreamServiceImpl implements GroundedChatStreamService {
    private static final Logger log = LoggerFactory.getLogger(GroundedChatStreamServiceImpl.class);
    private static final String EMPTY_CONTEXT_ANSWER = "\u5f53\u524d\u4e66\u7c4d\u4e2d\u6ca1\u6709\u627e\u5230\u53ef\u5f15\u7528\u7684\u5185\u5bb9\u3002";

    private final ChatSessionService chatSessions;
    private final RagContextBuilder contextBuilder;
    private final StreamingAnswerGenerator answerGenerator;
    private final CitationValidator citationValidator;
    private final Executor executor;
    private final long timeoutMs;

    public GroundedChatStreamServiceImpl(
            ChatSessionService chatSessions,
            RagContextBuilder contextBuilder,
            StreamingAnswerGenerator answerGenerator,
            CitationValidator citationValidator,
            @Qualifier("chatStreamExecutor") Executor executor,
            @Value("${chat.stream.timeout-ms:90000}") long timeoutMs) {
        this.chatSessions = chatSessions;
        this.contextBuilder = contextBuilder;
        this.answerGenerator = answerGenerator;
        this.citationValidator = citationValidator;
        this.executor = executor;
        this.timeoutMs = timeoutMs;
    }

    @Override
    public SseEmitter start(Long userId, Long bookId, ChatQuestionRequest request) {
        return start(userId, bookId, request, () -> {});
    }

    @Override
    public SseEmitter start(Long userId, Long bookId, ChatQuestionRequest request, Runnable onFinished) {
        Runnable finishHook = onFinished == null ? () -> {} : onFinished;
        SseEmitter emitter = createEmitter();
        StreamSession session = new StreamSession(userId, emitter, request);
        emitter.onCompletion(() -> {
            try {
                session.cancel();
            } finally {
                finishHook.run();
            }
        });
        emitter.onTimeout(() -> {
            try {
                session.timeout();
            } finally {
                finishHook.run();
            }
        });
        emitter.onError(exception -> {
            try {
                session.cancel();
            } finally {
                finishHook.run();
            }
        });
        executor.execute(() -> runAsUser(userId, () -> prepare(userId, bookId, request, session)));
        return emitter;
    }

    protected SseEmitter createEmitter() {
        return new SseEmitter(timeoutMs);
    }

    private void prepare(
            Long userId, Long bookId, ChatQuestionRequest request, StreamSession session) {
        try {
            var turn = chatSessions.startTurn(bookId, request);
            if (turn.answer() == null) {
                session.trackPendingTurn(turn);
            }
            session.meta(turn.sessionId(), turn.requestId());
            if (session.cancelled()) {
                session.releasePendingTurn("Client disconnected");
                return;
            }
            if (turn.answer() != null) {
                if (!"COMPLETED".equals(turn.answer().status())) {
                    session.fail(new BusinessException(409, "Chat turn is already in progress"));
                    return;
                }
                session.done(new GroundedAnswerVO(
                        turn.sessionId(),
                        turn.requestId(),
                        turn.answer().content(),
                        chatSessions.listAnswerCitations(turn.answer().id()).stream()
                                .map(com.readingagent.modules.chat.model.vo.ChatCitationVO::from)
                                .toList()));
                return;
            }

            List<ConversationMessage> history = chatSessions.recentCompletedMessages(
                    turn.sessionId(), turn.question().id(), 4);
            ContextPacket context = history.isEmpty()
                    ? contextBuilder.build(
                            bookId, request.question(), request.maxChunkIndex(), request.reviewSpineIndex())
                    : contextBuilder.build(
                            bookId, request.question(), request.maxChunkIndex(),
                            request.reviewSpineIndex(), history);
            if (session.cancelled()) {
                session.releasePendingTurn("Client disconnected");
                return;
            }
            if (context.citations().isEmpty()) {
                var answer = chatSessions.completeTurn(
                        turn.sessionId(), request.requestId(), EMPTY_CONTEXT_ANSWER, java.util.List.of());
                session.done(new GroundedAnswerVO(turn.sessionId(), turn.requestId(),
                        answer.content(), java.util.List.of()), EMPTY_CONTEXT_ANSWER);
                return;
            }
            // This endpoint has a persisted turn but no agent_runs row.
            var correlation = AiCallContext.current().withRun(null, turn.sessionId(), turn.requestId());
            AiCallContext.runWith(correlation, () -> streamModel(userId, turn, context, session));
        } catch (Throwable exception) {
            session.fail(exception);
        }
    }

    private void streamModel(
            Long userId, com.readingagent.modules.chat.model.vo.ChatTurnVO turn,
            ContextPacket context, StreamSession session) {
        StringBuilder answer = new StringBuilder();
        StringBuilder pending = new StringBuilder();
        Flux<String> stream = answerGenerator.stream(context)
                .timeout(Duration.ofMillis(timeoutMs))
                .filter(token -> token != null && !token.isEmpty());
        Disposable subscription = stream.subscribe(
                token -> {
                    answer.append(token);
                    String text = citationValidator.drainCompleteText(context, pending.append(token));
                    if (!text.isEmpty()) {
                        session.token(text);
                    }
                },
                session::fail,
                () -> {
                    if (!pending.isEmpty()) {
                        session.token(pending.toString());
                    }
                    runAsUser(userId, () -> finish(turn, context, answer.toString(), session));
                });
        session.subscription(subscription);
    }

    private void finish(
            com.readingagent.modules.chat.model.vo.ChatTurnVO turn,
            ContextPacket context,
            String rawAnswer,
            StreamSession session) {
        if (session.cancelled()) {
            return;
        }
        try {
            ValidatedAnswer validated = citationValidator.validate(context, rawAnswer);
            if (validated.citations().isEmpty()) {
                session.fail(new BusinessException(502, "Answer did not include valid citations"));
                return;
            }
            var answer = chatSessions.completeTurn(
                    turn.sessionId(), turn.requestId(), validated.text(), validated.citations());
            session.done(new GroundedAnswerVO(
                    turn.sessionId(),
                    turn.requestId(),
                    answer.content(),
                    validated.citations().stream()
                            .map(ChatCitationVO::from)
                            .toList()));
        } catch (Throwable exception) {
            session.fail(exception);
        }
    }

    private void runAsUser(Long userId, Runnable action) {
        UserContext.setUserId(userId);
        try {
            action.run();
        } finally {
            UserContext.clear();
        }
    }

    private final class StreamSession {
        private final Long userId;
        private final SseEmitter emitter;
        private final AtomicBoolean terminal = new AtomicBoolean();
        private final AtomicReference<Disposable> subscription = new AtomicReference<>();
        private final AtomicReference<com.readingagent.modules.chat.model.vo.ChatTurnVO> pendingTurn =
                new AtomicReference<>();

        private final long started = System.nanoTime();
        private final String chain;
        private final UUID requestId;
        private volatile Long sessionId;

        private StreamSession(Long userId, SseEmitter emitter, ChatQuestionRequest request) {
            this.userId = userId;
            this.emitter = emitter;
            this.requestId = request.requestId();
            this.sessionId = request.sessionId();
            this.chain = request.reviewSpineIndex() == null ? "BOOK_CHAT" : "CHAPTER_REVIEW";
        }

        private void report(String outcome, int code) {
            log.info("chain={} requestId={} sessionId={} outcome={} code={} elapsedMs={}",
                    chain, requestId, sessionId, outcome, code, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        }

        void trackPendingTurn(com.readingagent.modules.chat.model.vo.ChatTurnVO turn) {
            pendingTurn.set(turn);
        }

        void releasePendingTurn(String reason) {
            var turn = pendingTurn.getAndSet(null);
            if (turn == null) {
                return;
            }
            try {
                runAsUser(userId, () -> chatSessions.failTurn(turn.sessionId(), turn.requestId(), reason));
            } catch (RuntimeException exception) {
                log.warn("Cannot settle chat requestId={} cause={}", requestId, exception.getClass().getSimpleName());
            }
        }

        void meta(Long sessionId, UUID requestId) {
            this.sessionId = sessionId;
            send("meta", new ChatStreamMeta(sessionId, requestId));
        }

        void token(String text) {
            send("token", Map.of("text", text));
        }

        void done(GroundedAnswerVO answer) {
            done(answer, null);
        }

        void done(GroundedAnswerVO answer, String tokenText) {
            report("COMPLETED", 200);
            if (terminal.compareAndSet(false, true)) {
                pendingTurn.set(null);
                if (tokenText != null) {
                    sendRaw("token", Map.of("text", tokenText));
                }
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
            BusinessException business = mapException(exception);
            report(business.getCode() == 504 ? "MODEL_TIMEOUT" : "ERROR", business.getCode());
            releasePendingTurn(business.getMessage());
            try {
                emitter.send(SseEmitter.event()
                        .name("error")
                        .data(new ChatStreamError(business.getCode(), business.getMessage()),
                                MediaType.APPLICATION_JSON));
                emitter.complete();
            } catch (IOException sendFailure) {
                emitter.completeWithError(sendFailure);
            }
        }

        void cancel() {
            if (terminal.compareAndSet(false, true)) {
                dispose();
                report("DISCONNECTED", 0);
                releasePendingTurn("Chat stream cancelled");
            }
        }

        void timeout() {
            if (terminal.compareAndSet(false, true)) {
                dispose();
                report("SERVLET_TIMEOUT", 504);
                releasePendingTurn("Chat stream timed out");
            }
            emitter.completeWithError(new TimeoutException("Chat stream timed out"));
        }

        void subscription(Disposable disposable) {
            subscription.set(disposable);
            if (terminal.get()) {
                disposable.dispose();
            }
        }

        boolean cancelled() {
            return terminal.get();
        }

        private void send(String name, Object data) {
            if (terminal.get()) {
                return;
            }
            sendRaw(name, data);
        }

        private void sendRaw(String name, Object data) {
            try {
                emitter.send(SseEmitter.event()
                        .name(name)
                        .data(data, MediaType.APPLICATION_JSON));
            } catch (IOException exception) {
                cancel();
            }
        }

        private void dispose() {
            Disposable disposable = subscription.getAndSet(null);
            if (disposable != null && !disposable.isDisposed()) {
                disposable.dispose();
            }
        }

        private BusinessException mapException(Throwable exception) {
            if (exception instanceof BusinessException business) {
                return business;
            }
            if (exception instanceof TimeoutException) {
                return new BusinessException(504, "Language model request timed out");
            }
            log.error("Chat stream failed: {}", exception.getClass().getSimpleName());
            return new BusinessException(500, "Chat stream failed");
        }
    }
}
