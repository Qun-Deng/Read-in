package com.readingagent.modules.chat.controller;

import com.readingagent.common.result.Result;
import com.readingagent.common.security.AiRateLimiter;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.chat.model.dto.ChatQuestionRequest;
import com.readingagent.modules.chat.model.vo.ChatConversationVO;
import com.readingagent.modules.chat.model.vo.ChatSessionSummaryVO;
import com.readingagent.modules.chat.model.vo.GroundedAnswerVO;
import com.readingagent.modules.chat.service.ChatSessionService;
import com.readingagent.modules.chat.service.GroundedChatService;
import com.readingagent.modules.chat.service.GroundedChatStreamService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/books/{bookId}/chat")
public class BookChatController {
    private final GroundedChatService groundedChatService;
    private final GroundedChatStreamService streamService;
    private final ChatSessionService chatSessions;
    private final Optional<AiRateLimiter> rateLimiter;

    public BookChatController(
            GroundedChatService groundedChatService,
            GroundedChatStreamService streamService,
            ChatSessionService chatSessions) {
        this(groundedChatService, streamService, chatSessions, Optional.empty());
    }

    @Autowired
    public BookChatController(
            GroundedChatService groundedChatService,
            GroundedChatStreamService streamService,
            ChatSessionService chatSessions,
            Optional<AiRateLimiter> rateLimiter) {
        this.groundedChatService = groundedChatService;
        this.streamService = streamService;
        this.chatSessions = chatSessions;
        this.rateLimiter = rateLimiter == null ? Optional.empty() : rateLimiter;
    }

    @GetMapping("/sessions")
    public Result<List<ChatSessionSummaryVO>> sessions(@PathVariable Long bookId) {
        return Result.success(chatSessions.listSessions(bookId));
    }

    @GetMapping("/sessions/{sessionId}")
    public Result<ChatConversationVO> conversation(
            @PathVariable Long bookId,
            @PathVariable Long sessionId) {
        return Result.success(chatSessions.getConversation(bookId, sessionId));
    }

    @DeleteMapping("/sessions/{sessionId}")
    public Result<Void> deleteSession(
            @PathVariable Long bookId,
            @PathVariable Long sessionId) {
        chatSessions.deleteSession(bookId, sessionId);
        return Result.success(null);
    }

    @PostMapping
    public Result<GroundedAnswerVO> ask(
            @PathVariable Long bookId,
            @Valid @RequestBody ChatQuestionRequest request) {
        rateLimiter.ifPresent(limiter -> limiter.checkRequest(UserContext.getUserId()));
        return Result.success(groundedChatService.ask(bookId, request));
    }

    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @PathVariable Long bookId,
            @Valid @RequestBody ChatQuestionRequest request) {
        Long userId = UserContext.getUserId();
        AiRateLimiter.StreamPermit permit = rateLimiter
                .map(limiter -> limiter.acquireStream(userId))
                .orElseGet(AiRateLimiter.StreamPermit::noop);
        try {
            return streamService.start(userId, bookId, request, permit::close);
        } catch (RuntimeException exception) {
            permit.close();
            throw exception;
        }
    }
}
