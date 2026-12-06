package com.readingagent.modules.chat.service;

import com.readingagent.modules.chat.model.dto.ChatQuestionRequest;
import com.readingagent.modules.chat.model.vo.GroundedAnswerVO;

public interface GroundedChatService {

    GroundedAnswerVO ask(Long bookId, ChatQuestionRequest request);
}
