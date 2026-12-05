package com.readingagent.modules.reading.controller;

import com.readingagent.common.result.Result;
import com.readingagent.modules.reading.model.dto.RecordSessionRequest;
import com.readingagent.modules.reading.model.vo.ReadingSessionVO;
import com.readingagent.modules.reading.service.ReadingService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/books/{bookId}/sessions")
public class ReadingSessionController {
    private final ReadingService readingService;

    public ReadingSessionController(ReadingService readingService) {
        this.readingService = readingService;
    }

    @PostMapping
    public Result<ReadingSessionVO> record(
            @PathVariable Long bookId,
            @Valid @RequestBody RecordSessionRequest request) {
        return Result.success(readingService.recordSession(bookId, request));
    }
}
