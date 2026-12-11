package com.readingagent.modules.memory.controller;

import com.readingagent.common.result.Result;
import com.readingagent.modules.memory.model.ReaderMemoryBriefVO;
import com.readingagent.modules.memory.model.UpdateMemoryBriefRequest;
import com.readingagent.modules.memory.service.ReaderMemoryBriefService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST API for inspecting, manually editing, and recompiling the reader's {@code MEMORY.md} brief.
 */
@RestController
@RequestMapping("/api/memory/brief")
public class MemoryBriefController {
    private final ReaderMemoryBriefService briefService;

    public MemoryBriefController(ReaderMemoryBriefService briefService) {
        this.briefService = briefService;
    }

    @GetMapping
    public Result<ReaderMemoryBriefVO> get() {
        return Result.success(briefService.getOrCreateCurrent());
    }

    @PutMapping
    public Result<ReaderMemoryBriefVO> update(@Valid @RequestBody UpdateMemoryBriefRequest request) {
        return Result.success(briefService.updateCurrent(request.contentMd()));
    }

    @PostMapping("/refresh")
    public Result<ReaderMemoryBriefVO> refresh() {
        return Result.success(briefService.refreshCurrent());
    }
}
