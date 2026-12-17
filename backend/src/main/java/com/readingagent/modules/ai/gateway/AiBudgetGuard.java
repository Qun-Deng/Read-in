package com.readingagent.modules.ai.gateway;

import com.readingagent.modules.ai.gateway.AiUsageLedger.SpendTotals;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Enforces per-run, daily, and monthly token/USD cost budgets before invoking upstream models.
 * Supports BYOK exemption and soft degradation of non-critical background jobs (TITLE/MEMORY/DIGEST)
 * once daily spend crosses the configured warning threshold.
 */
@Service
public class AiBudgetGuard {

    public record BudgetDecision(
            boolean allowed,
            boolean softDegraded,
            String reasonCode,
            String message) {

        public static BudgetDecision allow() {
            return new BudgetDecision(true, false, null, null);
        }

        public static BudgetDecision deny(String reasonCode, String message, boolean softDegraded) {
            return new BudgetDecision(false, softDegraded, reasonCode, message);
        }
    }

    public record BudgetStatusVO(
            boolean enabled,
            boolean byokExempt,
            boolean userUsingByok,
            boolean softDegraded,
            long dailyTokensUsed,
            long dailyTokenLimit,
            BigDecimal dailyCostUsdUsed,
            BigDecimal dailyCostUsdLimit,
            BigDecimal monthlyCostUsdUsed,
            BigDecimal monthlyCostUsdLimit,
            long perRunTokenLimit,
            BigDecimal perRunCostUsdLimit) {
    }

    private final AiGatewayProperties properties;
    private final AiUsageLedger ledger;
    private final Clock clock;
    @Autowired
    private BudgetReservations reservations;

    @Autowired
    public AiBudgetGuard(AiGatewayProperties properties, AiUsageLedger ledger) {
        this(properties, ledger, Clock.systemUTC());
    }

    AiBudgetGuard(AiGatewayProperties properties, AiUsageLedger ledger, Clock clock) {
        this.properties = properties == null ? new AiGatewayProperties() : properties;
        this.ledger = ledger;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public BudgetDecision evaluate(Long userId, Long runId, AiPhase phase, boolean byok) {
        AiGatewayProperties.Budget cfg = properties.getBudget();
        if (!cfg.isEnabled()) {
            return BudgetDecision.allow();
        }
        if (byok && cfg.isByokExempt()) {
            return BudgetDecision.allow();
        }
        if (ledger == null || userId == null) {
            return BudgetDecision.allow();
        }

        boolean excludeByok = cfg.isByokExempt();
        AiPhase effectivePhase = phase == null ? AiPhase.OTHER : phase;

        // 1. Per-run budget cap
        if (runId != null) {
            SpendTotals runTotals = ledger.runSpend(runId, excludeByok);
            if (cfg.getPerRunTokenLimit() > 0 && runTotals.totalTokens() >= cfg.getPerRunTokenLimit()) {
                return BudgetDecision.deny(
                        "RUN_TOKEN_LIMIT",
                        "本次任务的 AI Token 用量已达上限，请缩小问题范围或开启新对话",
                        false);
            }
            if (isPositive(cfg.getPerRunCostUsdLimit())
                    && runTotals.totalCostUsd().compareTo(cfg.getPerRunCostUsdLimit()) >= 0) {
                return BudgetDecision.deny(
                        "RUN_COST_LIMIT",
                        "本次任务的 AI 费用已达单轮上限，请缩小问题范围或开启新对话",
                        false);
            }
        }

        // 2. Daily budget cap + background soft-degradation
        Instant startOfDay = LocalDate.now(clock).atStartOfDay(ZoneOffset.UTC).toInstant();
        SpendTotals daily = ledger.userSpendSince(userId, startOfDay, excludeByok);
        if (cfg.getDailyTokenLimit() > 0 && daily.totalTokens() >= cfg.getDailyTokenLimit()) {
            return BudgetDecision.deny(
                    "DAILY_TOKEN_LIMIT",
                    "今日 AI Token 额度已用完，请明日再试或在个人设置中配置个人 API Key",
                    false);
        }
        if (isPositive(cfg.getDailyCostUsdLimit())
                && daily.totalCostUsd().compareTo(cfg.getDailyCostUsdLimit()) >= 0) {
            return BudgetDecision.deny(
                    "DAILY_COST_LIMIT",
                    "今日 AI 费用预算已用完，请明日再试或在个人设置中配置个人 API Key",
                    false);
        }

        if (cfg.isSoftDegradeBackground() && effectivePhase.isBackground() && isAboveSoftThreshold(daily, cfg)) {
            return BudgetDecision.deny(
                    "BACKGROUND_SOFT_DEGRADE",
                    "接近每日预算上限，已自动降级跳过非核心后台任务（" + effectivePhase.name() + "）",
                    true);
        }

        // 3. Monthly budget cap
        Instant startOfMonth = LocalDate.now(clock).withDayOfMonth(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        SpendTotals monthly = ledger.userSpendSince(userId, startOfMonth, excludeByok);
        if (isPositive(cfg.getMonthlyCostUsdLimit())
                && monthly.totalCostUsd().compareTo(cfg.getMonthlyCostUsdLimit()) >= 0) {
            return BudgetDecision.deny(
                    "MONTHLY_COST_LIMIT",
                    "本月 AI 费用预算已用完，请下月再试或在个人设置中配置个人 API Key",
                    false);
        }

        return BudgetDecision.allow();
    }

    public BudgetStatusVO status(long userId, boolean userUsingByok) {
        AiGatewayProperties.Budget cfg = properties.getBudget();
        boolean excludeByok = cfg.isByokExempt();
        Instant startOfDay = LocalDate.now(clock).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant startOfMonth = LocalDate.now(clock).withDayOfMonth(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        SpendTotals daily = cfg.isEnabled() && reservations!=null ? reservations.used(userId,startOfDay)
                : ledger == null ? SpendTotals.zero() : ledger.userSpendSince(userId, startOfDay, excludeByok);
        SpendTotals monthly = cfg.isEnabled() && reservations!=null ? reservations.used(userId,startOfMonth)
                : ledger == null ? SpendTotals.zero() : ledger.userSpendSince(userId, startOfMonth, excludeByok);
        boolean softDegraded = cfg.isEnabled()
                && !(userUsingByok && cfg.isByokExempt())
                && cfg.isSoftDegradeBackground()
                && isAboveSoftThreshold(daily, cfg);
        return new BudgetStatusVO(
                cfg.isEnabled(),
                cfg.isByokExempt(),
                userUsingByok,
                softDegraded,
                daily.totalTokens(),
                cfg.getDailyTokenLimit(),
                scale(daily.totalCostUsd()),
                scale(cfg.getDailyCostUsdLimit()),
                scale(monthly.totalCostUsd()),
                scale(cfg.getMonthlyCostUsdLimit()),
                cfg.getPerRunTokenLimit(),
                scale(cfg.getPerRunCostUsdLimit()));
    }

    static boolean isAboveSoftThreshold(SpendTotals daily, AiGatewayProperties.Budget cfg) {
        double ratio = cfg.getSoftDegradeThresholdRatio();
        if (cfg.getDailyTokenLimit() > 0) {
            long threshold = (long) Math.floor(cfg.getDailyTokenLimit() * ratio);
            if (daily.totalTokens() >= Math.max(1L, threshold)) {
                return true;
            }
        }
        if (isPositive(cfg.getDailyCostUsdLimit())) {
            BigDecimal threshold = cfg.getDailyCostUsdLimit().multiply(BigDecimal.valueOf(ratio));
            if (daily.totalCostUsd().compareTo(threshold) >= 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPositive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }

    private static BigDecimal scale(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value).setScale(6, RoundingMode.HALF_UP);
    }
}
