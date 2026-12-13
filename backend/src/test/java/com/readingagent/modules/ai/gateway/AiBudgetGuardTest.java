package com.readingagent.modules.ai.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.readingagent.modules.ai.gateway.AiBudgetGuard.BudgetDecision;
import com.readingagent.modules.ai.gateway.AiUsageLedger.SpendTotals;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AiBudgetGuardTest {
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-12-13T10:00:00Z"), ZoneOffset.UTC);

    private AiGatewayProperties props;
    private AiUsageLedger ledger;
    private AiBudgetGuard guard;

    @BeforeEach
    void setUp() {
        props = new AiGatewayProperties();
        props.getBudget().setEnabled(true);
        props.getBudget().setDailyTokenLimit(10_000L);
        props.getBudget().setDailyCostUsdLimit(new BigDecimal("1.00"));
        props.getBudget().setMonthlyCostUsdLimit(new BigDecimal("10.00"));
        props.getBudget().setPerRunTokenLimit(3_000L);
        props.getBudget().setPerRunCostUsdLimit(new BigDecimal("0.20"));
        props.getBudget().setByokExempt(true);
        props.getBudget().setSoftDegradeBackground(true);
        props.getBudget().setSoftDegradeThresholdRatio(0.80);

        ledger = mock(AiUsageLedger.class);
        when(ledger.runSpend(eq(100L), anyBoolean())).thenReturn(SpendTotals.zero());
        when(ledger.userSpendSince(eq(1L), any(Instant.class), anyBoolean())).thenReturn(SpendTotals.zero());
        guard = new AiBudgetGuard(props, ledger, FIXED_CLOCK);
    }

    @Test
    void exemptsByokUsersWhenConfigured() {
        when(ledger.userSpendSince(eq(1L), any(Instant.class), anyBoolean()))
                .thenReturn(new SpendTotals(99_999L, new BigDecimal("99.00")));

        BudgetDecision decision = guard.evaluate(1L, 100L, AiPhase.ANSWER, true);
        assertThat(decision.allowed()).isTrue();
    }

    @Test
    void enforcesPerRunTokenLimit() {
        when(ledger.runSpend(100L, true)).thenReturn(new SpendTotals(3_000L, new BigDecimal("0.05")));

        BudgetDecision decision = guard.evaluate(1L, 100L, AiPhase.DECISION, false);
        assertThat(decision.allowed()).isFalse();
        assertThat(decision.reasonCode()).isEqualTo("RUN_TOKEN_LIMIT");
    }

    @Test
    void softDegradesBackgroundPhasesAboveThresholdWhileAllowingForeground() {
        // 85% of 10,000 daily tokens
        when(ledger.userSpendSince(eq(1L), any(Instant.class), eq(true)))
                .thenReturn(new SpendTotals(8_500L, new BigDecimal("0.40")));

        BudgetDecision bgTitle = guard.evaluate(1L, 100L, AiPhase.TITLE, false);
        assertThat(bgTitle.allowed()).isFalse();
        assertThat(bgTitle.softDegraded()).isTrue();
        assertThat(bgTitle.reasonCode()).isEqualTo("BACKGROUND_SOFT_DEGRADE");

        BudgetDecision bgMemory = guard.evaluate(1L, 100L, AiPhase.MEMORY, false);
        assertThat(bgMemory.allowed()).isFalse();
        assertThat(bgMemory.reasonCode()).isEqualTo("BACKGROUND_SOFT_DEGRADE");

        BudgetDecision fgAnswer = guard.evaluate(1L, 100L, AiPhase.ANSWER, false);
        assertThat(fgAnswer.allowed()).isTrue();
    }

    @Test
    void enforcesHardDailyAndMonthlyCostLimits() {
        when(ledger.userSpendSince(eq(1L), eq(Instant.parse("2026-12-13T00:00:00Z")), eq(true)))
                .thenReturn(new SpendTotals(2_000L, new BigDecimal("0.50")));
        when(ledger.userSpendSince(eq(1L), eq(Instant.parse("2026-12-01T00:00:00Z")), eq(true)))
                .thenReturn(new SpendTotals(50_000L, new BigDecimal("10.00")));

        BudgetDecision monthly = guard.evaluate(1L, null, AiPhase.ANSWER, false);
        assertThat(monthly.allowed()).isFalse();
        assertThat(monthly.reasonCode()).isEqualTo("MONTHLY_COST_LIMIT");

        when(ledger.userSpendSince(eq(1L), eq(Instant.parse("2026-12-13T00:00:00Z")), eq(true)))
                .thenReturn(new SpendTotals(2_000L, new BigDecimal("1.00")));
        BudgetDecision daily = guard.evaluate(1L, null, AiPhase.ANSWER, false);
        assertThat(daily.allowed()).isFalse();
        assertThat(daily.reasonCode()).isEqualTo("DAILY_COST_LIMIT");
    }
}
