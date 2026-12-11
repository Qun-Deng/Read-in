package com.readingagent.modules.chat.service;

import com.readingagent.modules.chat.model.dto.ChatQuestionRequest;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

public interface GroundedChatStreamService {

    SseEmitter start(Long userId, Long bookId, ChatQuestionRequest request);

    default SseEmitter start(Long userId, Long bookId, ChatQuestionRequest request, Runnable onFinished) {
        return start(userId, bookId, request);
    }
}
