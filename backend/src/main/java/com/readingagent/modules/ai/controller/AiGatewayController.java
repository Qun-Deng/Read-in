package com.readingagent.modules.ai.controller;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.result.Result;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiBudgetGuard;
import com.readingagent.modules.ai.gateway.AiBudgetGuard.BudgetStatusVO;
import com.readingagent.modules.ai.gateway.AiGatewayProperties;
import com.readingagent.modules.ai.gateway.AiUsageLedger;
import com.readingagent.modules.ai.gateway.AiUsageLedger.AiRunUsageVO;
import com.readingagent.modules.ai.gateway.AiUsageLedger.AiUsageSummaryVO;
import com.readingagent.modules.ai.resilience.LlmResilienceGuard;
import com.readingagent.modules.ai.routing.UserAiModelRouter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authenticated observability and budget endpoints for the AI Gateway.
 */
@RestController
@RequestMapping("/api/ai")
public class AiGatewayController {
    private static final int DEFAULT_WINDOW_DAYS = 30;

    public record GatewayStatusVO(
            boolean routingEnabled,
            boolean budgetEnabled,
            boolean streamUsageEnabled,
            boolean userUsingByok,
            List<String> providers,
            Map<String, Map<String, Object>> routes,
            Map<String, String> circuitBreakers) {
    }

    private final AiUsageLedger ledger;
    private final AiBudgetGuard budgetGuard;
    private final UserAiModelRouter router;
    private final AiGatewayProperties properties;
    private final Optional<LlmResilienceGuard> resilienceGuard;

    @Autowired
    public AiGatewayController(
            AiUsageLedger ledger,
            AiBudgetGuard budgetGuard,
            UserAiModelRouter router,
            AiGatewayProperties properties,
            Optional<LlmResilienceGuard> resilienceGuard) {
        this.ledger = ledger;
        this.budgetGuard = budgetGuard;
        this.router = router;
        this.properties = properties;
        this.resilienceGuard = resilienceGuard == null ? Optional.empty() : resilienceGuard;
    }

    @GetMapping("/usage/summary")
    public Result<AiUsageSummaryVO> usageSummary(@RequestParam(required = false) Integer days) {
        long userId = currentUser();
        int window = days == null ? DEFAULT_WINDOW_DAYS : days;
        return Result.success(ledger.summarizeUser(userId, window));
    }

    @GetMapping("/usage/runs/{runId}")
    public Result<AiRunUsageVO> runUsage(@PathVariable long runId) {
        long userId = currentUser();
        return Result.success(ledger.findRunUsage(userId, runId));
    }

    @GetMapping("/budget")
    public Result<BudgetStatusVO> budget() {
        long userId = currentUser();
        boolean byok = router.hasUserByok(userId);
        return Result.success(budgetGuard.status(userId, byok));
    }

    @GetMapping("/gateway/status")
    public Result<GatewayStatusVO> gatewayStatus() {
        long userId = currentUser();
        boolean byok = router.hasUserByok(userId);
        Map<String, String> breakers = resilienceGuard
                .map(LlmResilienceGuard::allProviderStates)
                .orElseGet(Map::of);
        return Result.success(new GatewayStatusVO(
                properties.getRouting().isEnabled(),
                properties.getBudget().isEnabled(),
                properties.isStreamUsageEnabled(),
                byok,
                router.configuredProviderNames(),
                router.configuredRoutesSummary(),
                breakers));
    }

    private static long currentUser() {
        Long id = UserContext.getUserId();
        if (id == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return id;
    }
}
