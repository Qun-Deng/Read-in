package com.readingagent.modules.memory.controller;

import com.readingagent.common.result.Result;
import com.readingagent.modules.memory.model.ReaderMemoryVO;
import com.readingagent.modules.memory.service.MemoryService;
import com.readingagent.modules.memory.service.MemorySources;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PutMapping;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/memories")
public class MemoryController {
    private final MemoryService memoryService;

    private final MemorySources sources;

    public MemoryController(MemoryService memoryService, MemorySources sources) {
        this.sources = sources;
        this.memoryService = memoryService;
    }

    @GetMapping
    public Result<List<ReaderMemoryVO>> list(@RequestParam(defaultValue = "false") boolean includeDisabled) {
        return Result.success(includeDisabled ? memoryService.managed() : memoryService.listActive());
    }

    @PutMapping("/{id}/enabled")
    public Result<Void> enable(@PathVariable long id, @RequestParam boolean value) {
        memoryService.setEnabled(id, value);
        return Result.success();
    }

    @GetMapping("/{id}/sources")
    public Result<MemorySources.Context> sources(@PathVariable long id, @RequestParam(required = false) Long before) {
        return Result.success(sources.read(id, before == null ? Long.MAX_VALUE : before));
    }

    @DeleteMapping("/{memoryId}")
    public Result<Void> forget(@PathVariable Long memoryId) {
        memoryService.forget(memoryId);
        return Result.success();
    }
}
