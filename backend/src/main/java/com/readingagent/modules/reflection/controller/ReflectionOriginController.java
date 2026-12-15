package com.readingagent.modules.reflection.controller;

import com.readingagent.common.result.Result;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.reflection.model.vo.ReflectionVO;
import com.readingagent.modules.reflection.service.ReflectionOriginService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ReflectionOriginController {
    private final ReflectionOriginService origins;

    public ReflectionOriginController(ReflectionOriginService origins) {
        this.origins = origins;
    }

    record SaveAnswer(@NotNull UUID requestId, @NotNull UUID saveId, @NotBlank @Size(max=10000) String content) {}

    @PostMapping("/api/books/{bookId}/reflections/from-answer")
    public Result<ReflectionVO> save(@PathVariable long bookId, @Valid @RequestBody SaveAnswer body) {
        return Result.success(origins.save(bookId, body.requestId(), body.saveId(), body.content()));
    }

    @GetMapping("/api/books/{bookId}/reflections/{id}")
    public Result<ReflectionVO> find(@PathVariable long bookId, @PathVariable long id) {
        var result = origins.find(id);
        if (result.bookId() != bookId) throw new BusinessException(404, "札记不存在");
        return Result.success(result);
    }

    @GetMapping("/api/reflections/{id}/sources")
    public Result<List<ReflectionOriginService.Source>> sources(@PathVariable long id) {
        return Result.success(origins.sources(id));
    }
}
