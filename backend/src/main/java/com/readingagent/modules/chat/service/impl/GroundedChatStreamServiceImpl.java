package com.readingagent.modules.chat.service.impl;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.chat.generation.StreamingAnswerGenerator;
import com.readingagent.modules.chat.model.dto.ChatQuestionRequest;
import com.readingagent.modules.assistant.service.AgentSseStream;
import com.readingagent.modules.chat.model.vo.ChatTurnVO;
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
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.BaseSubscriber;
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
        SseEmitter emitter = createEmitter();
        String chain = request.reviewSpineIndex() == null ? "BOOK_CHAT" : "CHAPTER_REVIEW";
        var stream = new AgentSseStream(emitter, chain, request.requestId(), request.sessionId(), onFinished);
        var session = new StreamSession(userId, stream);
        executor.execute(() -> UserContext.runAs(userId, () -> prepare(userId, bookId, request, session)));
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
                session.stream.stage(AgentSseStream.Stage.REPLAY);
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
                if (!session.beginCommit()) return;
                var answer = chatSessions.completeTurn(
                        turn.sessionId(), request.requestId(), EMPTY_CONTEXT_ANSWER, java.util.List.of());
                session.token(EMPTY_CONTEXT_ANSWER);
                session.done(new GroundedAnswerVO(turn.sessionId(), turn.requestId(),
                        answer.content(), List.of()));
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
            Long userId, ChatTurnVO turn,
            ContextPacket context, StreamSession session) {
        StringBuilder answer = new StringBuilder();
        StringBuilder pending = new StringBuilder();
        Flux<String> stream = answerGenerator.stream(context)
                .timeout(Duration.ofMillis(timeoutMs))
                .filter(token -> token != null && !token.isEmpty());
        var subscriber = new BaseSubscriber<String>() {
            @Override protected void hookOnNext(String token) {
                answer.append(token);
                String text = citationValidator.drainCompleteText(context, pending.append(token));
                if (!text.isEmpty()) session.token(text);
            }
            @Override protected void hookOnError(Throwable error) { session.fail(error); }
            @Override protected void hookOnComplete() {
                if (!pending.isEmpty()) session.token(pending.toString());
                UserContext.runAs(userId, () -> finish(turn, context, answer.toString(), session));
            }
        };
        session.stream.stage(AgentSseStream.Stage.ANSWER);
        session.stream.subscription(subscriber);
        if (!session.cancelled()) stream.subscribe(subscriber);
    }

    private void finish(
            ChatTurnVO turn,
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
            if (!session.beginCommit()) return;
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

    /** Persistence and citation formats stay local, transport termination is shared. */
    private final class StreamSession {
        private final Long userId;
        private final AgentSseStream stream;
        private final AtomicReference<ChatTurnVO> pendingTurn = new AtomicReference<>();

        private StreamSession(Long userId, AgentSseStream stream) {
            this.userId = userId;
            this.stream = stream;
        }

        void trackPendingTurn(ChatTurnVO turn) {
            pendingTurn.set(turn);
            stream.onAbort(error -> {
                if (stream.claimTurn()) releasePendingTurn(error instanceof TimeoutException
                        ? "Chat stream timed out" : "Chat stream cancelled");
            });
        }

        void releasePendingTurn(String reason) {
            var turn = pendingTurn.getAndSet(null);
            if (turn == null) return;
            try {
                UserContext.runAs(userId, () -> chatSessions.failTurn(turn.sessionId(), turn.requestId(), reason));
            } catch (RuntimeException error) {
                log.warn("Cannot settle chat requestId={} cause={}", turn.requestId(), error.getClass().getSimpleName());
            }
        }

        void meta(Long sessionId, UUID requestId) {
            stream.bind(sessionId, null);
            stream.send("meta", new ChatStreamMeta(sessionId, requestId));
        }

        void token(String text) { stream.send("token", Map.of("text", text)); }

        boolean beginCommit() {
            if (!stream.claimTurn()) return false;
            stream.stage(AgentSseStream.Stage.COMMIT);
            return true;
        }

        void done(GroundedAnswerVO answer) {
            pendingTurn.set(null);
            stream.done(answer);
        }

        void fail(Throwable error) {
            var failure = error instanceof BusinessException business ? business
                    : error instanceof TimeoutException ? new BusinessException(504, "Language model request timed out")
                    : new BusinessException(500, "Chat stream failed");
            releasePendingTurn(failure.getMessage());
            stream.fail(error instanceof TimeoutException ? error : failure);
        }

        boolean cancelled() { return stream.cancelled(); }
    }
}
