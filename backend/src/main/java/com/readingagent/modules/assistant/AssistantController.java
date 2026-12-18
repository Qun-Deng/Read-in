package com.readingagent.modules.assistant;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.result.Result;
import com.readingagent.common.security.AiRateLimiter;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.graph.AgentMetricsVO;
import com.readingagent.modules.agent.graph.AgentRunVO;
import com.readingagent.modules.agent.graph.AgentTraceQueryService;
import com.readingagent.modules.assistant.model.AssistantQuestionRequest;
import com.readingagent.modules.assistant.model.RenameAssistantSessionRequest;
import com.readingagent.modules.assistant.model.vo.AssistantConversationVO;
import com.readingagent.modules.assistant.model.vo.AssistantSessionVO;
import com.readingagent.modules.assistant.service.AssistantConversationStore;
import com.readingagent.modules.assistant.service.AssistantStreamService;
import jakarta.validation.Valid;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 伴读助手: questions about the whole library, answered with citations to notes, reflections and passages. */
@RestController
@RequestMapping("/api/assistant")
public class AssistantController {
    private final AssistantStreamService streamService;
    private final AssistantConversationStore store;
    private final AgentTraceQueryService traceQueryService;
    private final Optional<AiRateLimiter> rateLimiter;
    private final ZoneId defaultZone;

    @Autowired
    public AssistantController(
            AssistantStreamService streamService,
            AssistantConversationStore store,
            AgentTraceQueryService traceQueryService,
            Optional<AiRateLimiter> rateLimiter,
            @Value("${reading.default-zone:Asia/Shanghai}") String defaultZone) {
        this.streamService = streamService;
        this.store = store;
        this.traceQueryService = traceQueryService;
        this.rateLimiter = rateLimiter == null ? Optional.empty() : rateLimiter;
        this.defaultZone = ZoneId.of(defaultZone);
    }

    /** @deprecated Frozen compatibility stream. New clients use {@code POST /api/agent/stream}. */
    @Deprecated
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @Valid @RequestBody AssistantQuestionRequest request,
            @RequestParam(required = false) String tz) {
        Long userId = UserContext.getUserId();
        ZoneId resolvedZone = zone(tz);
        AiRateLimiter.StreamPermit permit = rateLimiter
                .map(limiter -> limiter.acquireStream(userId))
                .orElseGet(AiRateLimiter.StreamPermit::noop);
        try {
            return streamService.start(userId, request, resolvedZone, permit::close);
        } catch (RuntimeException exception) {
            permit.close();
            throw exception;
        }
    }

    @GetMapping("/sessions")
    public Result<List<AssistantSessionVO>> sessions() {
        return Result.success(store.sessions(UserContext.getUserId()));
    }

    @GetMapping("/sessions/{sessionId}")
    public Result<AssistantConversationVO> conversation(@PathVariable Long sessionId) {
        return Result.success(store.conversation(UserContext.getUserId(), sessionId));
    }

    @PatchMapping("/sessions/{sessionId}")
    public Result<AssistantSessionVO> renameSession(
            @PathVariable Long sessionId,
            @Valid @RequestBody RenameAssistantSessionRequest request) {
        return Result.success(store.renameSession(UserContext.getUserId(), sessionId, request.title()));
    }

    @DeleteMapping("/sessions/{sessionId}")
    public Result<Void> deleteSession(@PathVariable Long sessionId) {
        store.deleteSession(UserContext.getUserId(), sessionId);
        return Result.success(null);
    }

    @GetMapping("/runs")
    public Result<List<AgentRunVO>> runs(@RequestParam(required = false) Integer limit) {
        return Result.success(traceQueryService.listRecentRuns(limit));
    }

    @GetMapping("/runs/{runId}")
    public Result<AgentRunVO> run(@PathVariable Long runId) {
        return Result.success(traceQueryService.getRun(runId));
    }

    @GetMapping("/metrics")
    public Result<AgentMetricsVO> metrics(@RequestParam(required = false) Integer days) {
        return Result.success(traceQueryService.metrics(days));
    }

    private ZoneId zone(String tz) {
        if (tz == null || tz.isBlank()) {
            return defaultZone;
        }
        try {
            return ZoneId.of(tz);
        } catch (DateTimeException exception) {
            throw new BusinessException("tz must be a valid IANA time zone");
        }
    }
}
