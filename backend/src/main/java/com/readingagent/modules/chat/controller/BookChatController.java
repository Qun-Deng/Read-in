package com.readingagent.modules.chat.controller;

import com.readingagent.common.result.Result;
import com.readingagent.modules.chat.model.dto.ChatQuestionRequest;
import com.readingagent.modules.chat.model.vo.GroundedAnswerVO;
import com.readingagent.modules.chat.service.GroundedChatService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/books/{bookId}/chat")
public class BookChatController {
    private final GroundedChatService groundedChatService;

    public BookChatController(GroundedChatService groundedChatService) {
        this.groundedChatService = groundedChatService;
    }

    @PostMapping
    public Result<GroundedAnswerVO> ask(
            @PathVariable Long bookId,
            @Valid @RequestBody ChatQuestionRequest request) {
        return Result.success(groundedChatService.ask(bookId, request));
    }
}
