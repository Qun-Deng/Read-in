package com.readingagent.modules.chat.service.impl;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.assistant.service.AgentSseStream;
import com.readingagent.modules.assistant.service.LegacyStreamDelivery;
import com.readingagent.modules.chat.generation.StreamingAnswerGenerator;
import com.readingagent.modules.chat.model.dto.ChatQuestionRequest;
import com.readingagent.modules.chat.model.vo.ChatCitationVO;
import com.readingagent.modules.chat.model.vo.ChatStreamMeta;
import com.readingagent.modules.chat.model.vo.ChatTurnVO;
import com.readingagent.modules.chat.model.vo.GroundedAnswerVO;
import com.readingagent.modules.chat.service.ChatSessionService;
import com.readingagent.modules.chat.service.GroundedChatStreamService;
import com.readingagent.modules.rag.citation.CitationValidator;
import com.readingagent.modules.rag.citation.ValidatedAnswer;
import com.readingagent.modules.rag.context.ContextPacket;
import com.readingagent.modules.rag.context.ConversationMessage;
import com.readingagent.modules.rag.context.RagContextBuilder;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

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
        LegacyStreamDelivery.submit(executor, userId, stream, timeoutMs,
                delivery -> prepare(bookId, request, stream, delivery));
        return emitter;
    }

    protected SseEmitter createEmitter() {
        return new SseEmitter(timeoutMs);
    }

    private void prepare(Long bookId, ChatQuestionRequest request, AgentSseStream stream,
                         LegacyStreamDelivery delivery) {
        var turn = chatSessions.startTurn(bookId, request);
        stream.bind(turn.sessionId(), null);
        if (turn.answer() != null) {
            stream.send("meta", new ChatStreamMeta(turn.sessionId(), turn.requestId()));
            stream.stage(AgentSseStream.Stage.REPLAY);
            if (!"COMPLETED".equals(turn.answer().status())) {
                stream.fail(new BusinessException(409, "Chat turn is already in progress"));
                return;
            }
            delivery.checkActive();
            stream.done(new GroundedAnswerVO(turn.sessionId(), turn.requestId(), turn.answer().content(),
                    chatSessions.listAnswerCitations(turn.answer().id()).stream().map(ChatCitationVO::from).toList()));
            return;
        }

        // This endpoint has a persisted turn but no agent_runs row.
        var correlation = AiCallContext.current().withRun(null, turn.sessionId(), turn.requestId());
        AiCallContext.runWith(correlation, () -> {
            GroundedAnswerVO result;
            try {
                stream.send("meta", new ChatStreamMeta(turn.sessionId(), turn.requestId()));
                result = answer(bookId, request, turn, stream, delivery);
            } catch (Throwable error) {
                failTurn(turn, stream, delivery.failure(error));
                return;
            }
            if (result.citations().isEmpty()) stream.send("token", Map.of("text", EMPTY_CONTEXT_ANSWER));
            stream.done(result);
        });
    }

    private GroundedAnswerVO answer(Long bookId, ChatQuestionRequest request, ChatTurnVO turn,
                                    AgentSseStream stream, LegacyStreamDelivery delivery) {
        delivery.checkActive();
        List<ConversationMessage> history = chatSessions.recentCompletedMessages(
                turn.sessionId(), turn.question().id(), 4);
        delivery.checkActive();
        ContextPacket context = history.isEmpty()
                ? contextBuilder.build(bookId, request.question(), request.maxChunkIndex(), request.reviewSpineIndex())
                : contextBuilder.build(bookId, request.question(), request.maxChunkIndex(),
                        request.reviewSpineIndex(), history);
        delivery.checkActive();
        if (context.citations().isEmpty()) {
            delivery.beginCommit();
            stream.stage(AgentSseStream.Stage.COMMIT);
            var answer = chatSessions.completeTurn(turn.sessionId(), turn.requestId(), EMPTY_CONTEXT_ANSWER, List.of());
            return new GroundedAnswerVO(turn.sessionId(), turn.requestId(), answer.content(), List.of());
        }

        stream.stage(AgentSseStream.Stage.ANSWER);
        StringBuilder raw = new StringBuilder();
        StringBuilder pending = new StringBuilder();
        delivery.consume(answerGenerator.stream(context), token -> {
            raw.append(token);
            String text = citationValidator.drainCompleteText(context, pending.append(token));
            if (!text.isEmpty()) stream.send("token", Map.of("text", text));
        });
        if (!pending.isEmpty()) stream.send("token", Map.of("text", pending.toString()));
        stream.stage(AgentSseStream.Stage.VALIDATION);
        ValidatedAnswer validated = citationValidator.validate(context, raw.toString());
        if (validated.citations().isEmpty()) {
            throw new BusinessException(502, "Answer did not include valid citations");
        }
        delivery.beginCommit();
        stream.stage(AgentSseStream.Stage.COMMIT);
        var answer = chatSessions.completeTurn(
                turn.sessionId(), turn.requestId(), validated.text(), validated.citations());
        return new GroundedAnswerVO(turn.sessionId(), turn.requestId(), answer.content(),
                validated.citations().stream().map(ChatCitationVO::from).toList());
    }

    private void failTurn(ChatTurnVO turn, AgentSseStream stream, Throwable error) {
        var failure = error instanceof BusinessException business ? business
                : error instanceof TimeoutException ? new BusinessException(504, "Language model request timed out")
                : new BusinessException(500, "Chat stream failed");
        String reason = error instanceof CancellationException ? "Chat stream cancelled"
                : stream.cancelled() && error instanceof TimeoutException ? "Chat stream timed out"
                : failure.getMessage();
        try {
            chatSessions.failTurn(turn.sessionId(), turn.requestId(), reason);
        } catch (RuntimeException exception) {
            log.warn("Cannot settle chat requestId={} cause={}", turn.requestId(), exception.getClass().getSimpleName());
        }
        stream.fail(error instanceof TimeoutException ? error : failure);
    }
}
