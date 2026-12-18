package com.readingagent.modules.ai.gateway;

import com.readingagent.common.exception.BusinessException;
import java.math.BigDecimal;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.prompt.Prompt;
import static org.assertj.core.api.Assertions.*;

class TurnAllowanceTest {
    @Test
    void aLowEstimateCannotAuthorizeMoreTokensOrMoney() {
        var prices = new AiPricingCatalog();
        var prompt = new Prompt("中文", org.springframework.ai.openai.OpenAiChatOptions.builder().maxTokens(10).build());
        var tokens = new TurnAllowance(() -> {}, 2, 175, BigDecimal.ZERO);
        var money = new TurnAllowance(() -> {}, 2, 1000, new BigDecimal("0.00006179"));
        for (var allowance : java.util.List.of(tokens, money)) {
            assertThatThrownBy(() -> allowance.reserve(prompt, "deepseek-flash", prices))
                    .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(429));
        }
        new TurnAllowance(() -> {}, 1, 176, new BigDecimal("0.00006180")).reserve(prompt, "deepseek-flash", prices);
    }

    @Test
    void childContextsCannotCreateExtraProviderAttempts() {
        var allowance = new TurnAllowance(() -> {}, 3, 50000, BigDecimal.ZERO);
        var context = AiCallContext.Snapshot.empty().withAllowance(allowance);
        long succeeded = IntStream.range(0, 40).parallel().filter(i -> {
            try {
                context.withTaskAndPhase("child", AiPhase.DIGEST).allowance().reserve(new Prompt("test"), "test", null);
                return true;
            } catch (BusinessException e) {
                assertThat(e.getCode()).isEqualTo(429);
                return false;
            }
        }).count();
        assertThat(succeeded).isEqualTo(3);
    }
}
