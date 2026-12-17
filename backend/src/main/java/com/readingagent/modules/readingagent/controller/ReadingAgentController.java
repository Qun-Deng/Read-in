package com.readingagent.modules.readingagent.controller;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.result.Result;
import com.readingagent.common.security.AiRateLimiter;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.readingagent.mcp.McpServerStatusVO;
import com.readingagent.modules.readingagent.mcp.McpToolInvoker;
import com.readingagent.modules.readingagent.model.ConfirmAgentProposalRequest;
import com.readingagent.modules.readingagent.model.ConfirmAgentProposalResponseVO;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.service.AgentActionProposalService;
import com.readingagent.modules.readingagent.service.AgentConversationStore;
import com.readingagent.modules.readingagent.service.ReadingAgentStreamService;
import jakarta.validation.Valid;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Unified Reading Agent endpoint handling all reading granularities
 * ({@code SELECTION}, {@code CHAPTER}, {@code READ_SO_FAR}, {@code WHOLE_BOOK}, {@code LIBRARY})
 * and Human-in-the-Loop proposal confirmation.
 */
@RestController
@RequestMapping("/api/agent")
public class ReadingAgentController {
    private final ReadingAgentStreamService streamService;
    private final AgentConversationStore store;
    private final Optional<AgentActionProposalService> proposalService;
    private final Optional<McpToolInvoker> mcpToolInvoker;
    private final Optional<AiRateLimiter> rateLimiter;
    private final ZoneId defaultZone;

    @Autowired
    public ReadingAgentController(
            ReadingAgentStreamService streamService,
            AgentConversationStore store,
            Optional<AgentActionProposalService> proposalService,
            Optional<McpToolInvoker> mcpToolInvoker,
            Optional<AiRateLimiter> rateLimiter,
            @Value("${reading.default-zone:Asia/Shanghai}") String defaultZone) {
        this.streamService = streamService;
        this.store = store;
        this.proposalService = proposalService == null ? Optional.empty() : proposalService;
        this.mcpToolInvoker = mcpToolInvoker == null ? Optional.empty() : mcpToolInvoker;
        this.rateLimiter = rateLimiter == null ? Optional.empty() : rateLimiter;
        this.defaultZone = ZoneId.of(defaultZone);
    }

    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @Valid @RequestBody ReadingAgentRequest request,
            @RequestParam(required = false) String tz) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        ZoneId resolvedZone = resolveZone(tz);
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

    @PostMapping("/links/{sessionId}/close")
    public Result<Boolean> closeLink(@PathVariable long sessionId) {
        Long user = UserContext.getUserId();
        if (user == null) throw new BusinessException(401, "Unauthorized");
        store.closeLink(user, sessionId);
        return Result.success(true);
    }

    @GetMapping("/requests/{requestId}")
    public Result<AgentConversationStore.TurnStatus> status(@PathVariable java.util.UUID requestId) {
        return Result.success(store.status(currentUser(),requestId));
    }

    @PostMapping("/requests/{requestId}/cancel")
    public Result<AgentConversationStore.TurnStatus> cancel(@PathVariable java.util.UUID requestId) {
        return Result.success(store.cancel(currentUser(),requestId));
    }

    private long currentUser() {
        Long user=UserContext.getUserId();
        if (user==null) throw new BusinessException(401,"Unauthorized");
        return user;
    }

    @PostMapping("/proposals/confirm")
    public Result<ConfirmAgentProposalResponseVO> confirmProposal(
            @Valid @RequestBody ConfirmAgentProposalRequest request) {
        AgentActionProposalService service = proposalService.orElseThrow(
                () -> new BusinessException(503, "Proposal confirmation service is unavailable"));
        return Result.success(service.confirm(request));
    }

    @GetMapping("/mcp/status")
    public Result<List<McpServerStatusVO>> mcpStatus() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return Result.success(mcpToolInvoker.map(McpToolInvoker::status).orElseGet(List::of));
    }

    private ZoneId resolveZone(String tz) {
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
