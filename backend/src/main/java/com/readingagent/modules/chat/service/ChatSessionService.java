package com.readingagent.modules.chat.service;

import com.readingagent.modules.chat.model.dto.ChatQuestionRequest;
import com.readingagent.modules.chat.model.vo.ChatConversationVO;
import com.readingagent.modules.chat.model.vo.ChatMessageVO;
import com.readingagent.modules.chat.model.vo.ChatSessionSummaryVO;
import com.readingagent.modules.chat.model.vo.ChatTurnVO;
import com.readingagent.modules.rag.context.ContextCitation;
import com.readingagent.modules.rag.context.ConversationMessage;
import java.util.List;
import java.util.UUID;

public interface ChatSessionService {

    ChatTurnVO startTurn(Long bookId, ChatQuestionRequest request);

    ChatMessageVO completeTurn(
            Long sessionId,
            UUID requestId,
            String answer,
            List<ContextCitation> citations);

    void failTurn(Long sessionId, UUID requestId, String errorMessage);

    List<ContextCitation> listAnswerCitations(Long messageId);

    List<ChatMessageVO> listMessages(Long sessionId);

    List<ChatSessionSummaryVO> listSessions(Long bookId);

    ChatConversationVO getConversation(Long bookId, Long sessionId);

    void deleteSession(Long bookId, Long sessionId);

    List<ConversationMessage> recentCompletedMessages(
            Long sessionId, Long beforeMessageId, int limit);
}
