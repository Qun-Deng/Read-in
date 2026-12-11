package com.readingagent.modules.ai.controller;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.result.Result;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.service.UserAiConfigService;
import com.readingagent.modules.ai.service.UserAiConfigService.Settings;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/settings/deepseek")
public class UserAiConfigController {
    private final UserAiConfigService service;
    public UserAiConfigController(UserAiConfigService service) { this.service = service; }

    public record SaveRequest(String model, String apiKey) {
        @Override public String toString() { return "DeepSeek settings [redacted]"; }
    }

    @GetMapping
    public Result<Settings> get() { return Result.success(service.get(currentUser())); }

    @PutMapping
    public Result<Settings> save(@RequestBody SaveRequest request) {
        return Result.success(service.save(currentUser(), request.model(), request.apiKey()));
    }

    @DeleteMapping
    public Result<Void> remove() {
        service.remove(currentUser());
        return Result.success();
    }

    private static long currentUser() {
        Long id = UserContext.getUserId();
        if (id == null) throw new BusinessException(401, "Unauthorized");
        return id;
    }
}
