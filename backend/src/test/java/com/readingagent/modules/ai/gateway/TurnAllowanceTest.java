package com.readingagent.modules.ai.gateway;

import com.readingagent.common.exception.BusinessException;
import java.math.BigDecimal;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.prompt.Prompt;
import static org.assertj.core.api.Assertions.*;

class TurnAllowanceTest {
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
