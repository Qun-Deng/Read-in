package com.readingagent.modules.reading.controller;

import com.readingagent.common.result.Result;
import com.readingagent.modules.reading.model.dto.UpdateProgressRequest;
import com.readingagent.modules.reading.model.vo.ReadingProgressVO;
import com.readingagent.modules.reading.service.ReadingService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/books/{bookId}/progress")
public class ReadingController {
    private final ReadingService readingService;

    public ReadingController(ReadingService readingService) {
        this.readingService = readingService;
    }

    @PutMapping
    public Result<ReadingProgressVO> update(
            @PathVariable Long bookId,
            @Valid @RequestBody UpdateProgressRequest request) {
        return Result.success(readingService.updateProgress(bookId, request));
    }

    @GetMapping
    public Result<ReadingProgressVO> get(@PathVariable Long bookId) {
        return Result.success(readingService.getProgress(bookId));
    }
}
