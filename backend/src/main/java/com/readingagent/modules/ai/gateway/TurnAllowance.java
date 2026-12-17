package com.readingagent.modules.ai.gateway;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.TokenUsage;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.UsageSource;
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

    synchronized void reserve(Prompt prompt, String model, AiPricingCatalog pricing) {
        checkActive.run();
        var options = prompt.getOptions();
        Integer bound = AiGatewayService.outputBound(options);
        int output = bound == null ? 4096 : bound;
        int input = TokenUsageEstimator.estimatePromptTokens(prompt);
        long tokens = (long) input + output;
        if (callsLeft <= 0 || tokens > tokensLeft) {
            throw new BusinessException(429, "本次问答已达到调用或用量上限，请缩小问题范围。");
        }
        if (maxUsd.signum() > 0) {
            var cost = pricing.calculateCostUsd(model, new TokenUsage(input, output, null, UsageSource.ESTIMATED));
            if (cost == null || reserved.add(cost).compareTo(maxUsd) > 0) {
                throw new BusinessException(429, "无法在本次问答费用预算内继续生成。");
            }
            reserved = reserved.add(cost);
        }
        callsLeft--;
        tokensLeft -= tokens;
    }
}
