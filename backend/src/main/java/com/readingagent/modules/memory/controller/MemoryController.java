package com.readingagent.modules.memory.controller;

import com.readingagent.common.result.Result;
import com.readingagent.modules.memory.model.ReaderMemoryVO;
import com.readingagent.modules.memory.service.MemoryService;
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

    public MemoryController(MemoryService memoryService) {
        this.memoryService = memoryService;
    }

    @GetMapping
    public Result<List<ReaderMemoryVO>> list() {
        return Result.success(memoryService.listActive());
    }

    @DeleteMapping("/{memoryId}")
    public Result<Void> forget(@PathVariable Long memoryId) {
        memoryService.forget(memoryId);
        return Result.success();
    }
}
