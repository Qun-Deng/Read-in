package com.readingagent.modules.reflection.controller;

import com.readingagent.common.result.PageResult;
import com.readingagent.common.result.Result;
import com.readingagent.common.security.AiRateLimiter;
import com.readingagent.modules.reflection.model.dto.CreateReflectionRequest;
import com.readingagent.modules.reflection.model.dto.UpdateReflectionRequest;
import com.readingagent.modules.reflection.model.vo.ReflectionVO;
import com.readingagent.modules.reflection.service.ReflectionService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ReflectionController {
    private final ReflectionService reflectionService;
    private final AiRateLimiter rateLimiter;

    public ReflectionController(ReflectionService reflectionService, AiRateLimiter rateLimiter) {
        this.reflectionService = reflectionService;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping("/api/books/{bookId}/reflections")
    public Result<ReflectionVO> create(
            @PathVariable Long bookId,
            @Valid @RequestBody CreateReflectionRequest request) {
        rateLimiter.checkCurrentUserRequest();
        return Result.success(reflectionService.create(bookId, request));
    }

    @GetMapping("/api/reflections")
    public Result<PageResult<ReflectionVO>> list(
            @RequestParam(required = false) Long bookId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return Result.success(reflectionService.list(bookId, page, size));
    }

    @PatchMapping("/api/reflections/{reflectionId}")
    public Result<ReflectionVO> update(
            @PathVariable Long reflectionId,
            @Valid @RequestBody UpdateReflectionRequest request) {
        rateLimiter.checkCurrentUserRequest();
        return Result.success(reflectionService.update(reflectionId, request));
    }

    @DeleteMapping("/api/reflections/{reflectionId}")
    public Result<Void> delete(@PathVariable Long reflectionId) {
        reflectionService.delete(reflectionId);
        return Result.success();
    }
}
