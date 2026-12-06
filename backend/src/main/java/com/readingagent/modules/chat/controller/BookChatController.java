package com.readingagent.modules.chat.controller;

import com.readingagent.common.result.Result;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.chat.model.dto.ChatQuestionRequest;
import com.readingagent.modules.chat.model.vo.GroundedAnswerVO;
import com.readingagent.modules.chat.service.GroundedChatService;
import com.readingagent.modules.chat.service.GroundedChatStreamService;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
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

    public BookChatController(
            GroundedChatService groundedChatService,
            GroundedChatStreamService streamService) {
        this.groundedChatService = groundedChatService;
        this.streamService = streamService;
    }

    @PostMapping
    public Result<GroundedAnswerVO> ask(
            @PathVariable Long bookId,
            @Valid @RequestBody ChatQuestionRequest request) {
        return Result.success(groundedChatService.ask(bookId, request));
    }

    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @PathVariable Long bookId,
            @Valid @RequestBody ChatQuestionRequest request) {
        return streamService.start(UserContext.getUserId(), bookId, request);
    }
}
