package com.readingagent.modules.chat.service;

import com.readingagent.modules.chat.model.dto.ChatQuestionRequest;
import com.readingagent.modules.chat.model.vo.ChatConversationVO;
import com.readingagent.modules.chat.model.vo.ChatMessageVO;
import com.readingagent.modules.chat.model.vo.ChatSessionSummaryVO;
import com.readingagent.modules.chat.model.vo.ChatTurnVO;
import com.readingagent.modules.rag.context.ContextCitation;
import java.util.List;
import java.util.UUID;

public interface ChatSessionService {

    ChatTurnVO startTurn(Long bookId, ChatQuestionRequest request);

    ChatMessageVO completeTurn(
            Long sessionId,
            UUID requestId,
            String answer,
            List<ContextCitation> citations);

    List<ContextCitation> listAnswerCitations(Long messageId);

    List<ChatMessageVO> listMessages(Long sessionId);

    List<ChatSessionSummaryVO> listSessions(Long bookId);

    ChatConversationVO getConversation(Long bookId, Long sessionId);
}
