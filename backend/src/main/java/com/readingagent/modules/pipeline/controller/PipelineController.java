package com.readingagent.modules.pipeline.controller;

import com.readingagent.common.result.Result;
import com.readingagent.modules.pipeline.job.model.ParseJobVO;
import com.readingagent.modules.pipeline.service.PipelineService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/books/{bookId}")
public class PipelineController {
    private final PipelineService pipelineService;

    public PipelineController(PipelineService pipelineService) {
        this.pipelineService = pipelineService;
    }

    @GetMapping("/parse-status")
    public Result<ParseJobVO> status(@PathVariable Long bookId) {
        return Result.success(pipelineService.getStatus(bookId));
    }

    @PostMapping("/parse-retry")
    public Result<ParseJobVO> retry(@PathVariable Long bookId) {
        return Result.success(pipelineService.retry(bookId));
    }
}
