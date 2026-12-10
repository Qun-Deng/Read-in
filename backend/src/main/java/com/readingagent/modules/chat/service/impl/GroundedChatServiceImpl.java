package com.readingagent.modules.chat.service.impl;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.chat.generation.AnswerGenerator;
import com.readingagent.modules.chat.model.dto.ChatQuestionRequest;
import com.readingagent.modules.chat.model.vo.ChatCitationVO;
import com.readingagent.modules.chat.model.vo.ChatMessageVO;
import com.readingagent.modules.chat.model.vo.ChatTurnVO;
import com.readingagent.modules.chat.model.vo.GroundedAnswerVO;
import com.readingagent.modules.chat.service.ChatSessionService;
import com.readingagent.modules.chat.service.GroundedChatService;
import com.readingagent.modules.rag.citation.CitationValidator;
import com.readingagent.modules.rag.citation.ValidatedAnswer;
import com.readingagent.modules.rag.context.ContextPacket;
import com.readingagent.modules.rag.context.ConversationMessage;
import com.readingagent.modules.rag.context.RagContextBuilder;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class GroundedChatServiceImpl implements GroundedChatService {
    private static final String EMPTY_CONTEXT_ANSWER = "\u5f53\u524d\u4e66\u7c4d\u4e2d\u6ca1\u6709\u627e\u5230\u53ef\u5f15\u7528\u7684\u5185\u5bb9\u3002";

    private final ChatSessionService chatSessions;
    private final RagContextBuilder contextBuilder;
    private final AnswerGenerator answerGenerator;
    private final CitationValidator citationValidator;

    public GroundedChatServiceImpl(
            ChatSessionService chatSessions,
            RagContextBuilder contextBuilder,
            AnswerGenerator answerGenerator,
            CitationValidator citationValidator) {
        this.chatSessions = chatSessions;
        this.contextBuilder = contextBuilder;
        this.answerGenerator = answerGenerator;
        this.citationValidator = citationValidator;
    }

    @Override
    public GroundedAnswerVO ask(Long bookId, ChatQuestionRequest request) {
        ChatTurnVO turn = chatSessions.startTurn(bookId, request);
        if (turn.answer() != null) {
            if ("COMPLETED".equals(turn.answer().status())) {
                return completedAnswer(turn);
            }
            throw new BusinessException(409, "Chat turn is already in progress");
        }

        try {
            List<ConversationMessage> history = chatSessions.recentCompletedMessages(
                    turn.sessionId(), turn.question().id(), 4);
            ContextPacket context = history.isEmpty()
                    ? contextBuilder.build(
                            bookId, request.question(), request.maxChunkIndex(), request.reviewSpineIndex())
                    : contextBuilder.build(
                            bookId, request.question(), request.maxChunkIndex(),
                            request.reviewSpineIndex(), history);
            ValidatedAnswer validated;
            if (context.citations().isEmpty()) {
                validated = new ValidatedAnswer(EMPTY_CONTEXT_ANSWER, List.of());
            } else {
                String rawAnswer = answerGenerator.generate(context);
                validated = citationValidator.validate(context, rawAnswer);
                if (validated.citations().isEmpty()) {
                    throw new BusinessException(502, "Answer did not include valid citations");
                }
            }

            ChatMessageVO answer = chatSessions.completeTurn(
                    turn.sessionId(), request.requestId(), validated.text(), validated.citations());
            return new GroundedAnswerVO(turn.sessionId(), request.requestId(),
                    answer.content(), validated.citations().stream().map(ChatCitationVO::from).toList());
        } catch (RuntimeException exception) {
            chatSessions.failTurn(turn.sessionId(), request.requestId(), exception.getMessage());
            throw exception;
        }
    }

    private GroundedAnswerVO completedAnswer(ChatTurnVO turn) {
        return new GroundedAnswerVO(
                turn.sessionId(),
                turn.requestId(),
                turn.answer().content(),
                chatSessions.listAnswerCitations(turn.answer().id()).stream()
                        .map(ChatCitationVO::from)
                        .toList());
    }
}
