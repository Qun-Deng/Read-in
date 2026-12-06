package com.readingagent.modules.echo.controller;

import com.readingagent.common.result.Result;
import com.readingagent.modules.echo.model.EchoStatus;
import com.readingagent.modules.echo.model.vo.CrossBookEchoVO;
import com.readingagent.modules.echo.service.CrossBookEchoService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/echoes")
public class CrossBookEchoController {
    private final CrossBookEchoService echoService;

    public CrossBookEchoController(CrossBookEchoService echoService) {
        this.echoService = echoService;
    }

    @GetMapping
    public Result<List<CrossBookEchoVO>> list(
            @RequestParam(required = false) Long bookId,
            @RequestParam(defaultValue = "PENDING") EchoStatus status) {
        return Result.success(echoService.list(bookId, status));
    }

    @GetMapping("/{echoId}")
    public Result<CrossBookEchoVO> get(@PathVariable Long echoId) {
        return Result.success(echoService.get(echoId));
    }

    @PostMapping("/{echoId}/save")
    public Result<CrossBookEchoVO> save(@PathVariable Long echoId) {
        return Result.success(echoService.save(echoId));
    }

    @PostMapping("/{echoId}/ignore")
    public Result<CrossBookEchoVO> ignore(@PathVariable Long echoId) {
        return Result.success(echoService.ignore(echoId));
    }
}
