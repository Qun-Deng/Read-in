package com.readingagent.modules.ai.gateway;

import com.readingagent.common.exception.BusinessException;
import java.math.BigDecimal;
import org.springframework.ai.chat.prompt.Prompt;

/** Shared across parallel tools and provider failovers; reservations survive ambiguous failures. */
public final class TurnAllowance {
    private final Runnable checkActive;
    private final BigDecimal maxUsd;
    private int callsLeft;
    private long tokensLeft;
    private BigDecimal reserved = BigDecimal.ZERO;

    public TurnAllowance(Runnable checkActive, int calls, long tokens, BigDecimal maxUsd) {
        this.checkActive = checkActive;
        this.callsLeft = calls;
        this.tokensLeft = tokens;
        this.maxUsd = maxUsd;
    }

    /** Scheduling hint only. Each actual provider attempt must still reserve atomically. */
    public synchronized boolean hasCalls(int required) {
        checkActive.run();
        return callsLeft >= required;
    }

    void reserve(Prompt prompt, String model, AiPricingCatalog pricing) {
        reserve(BudgetReservations.promptBudget(prompt, model), model, pricing);
    }

    synchronized void reserve(BudgetReservations.PromptBudget budget, String model, AiPricingCatalog pricing) {
        checkActive.run();
        long tokens = budget.authorizedTokens();
        if (callsLeft <= 0 || tokens > tokensLeft) {
            throw new BusinessException(429, "本次问答已达到调用或用量上限，请缩小问题范围。");
        }
        if (maxUsd.signum() > 0) {
            var cost = pricing.costForTokens(model, budget.inputLimit(), budget.outputLimit());
            if (cost == null || reserved.add(cost).compareTo(maxUsd) > 0) {
                throw new BusinessException(429, "无法在本次问答费用预算内继续生成。");
            }
            reserved = reserved.add(cost);
        }
        callsLeft--;
        tokensLeft -= tokens;
    }
}
