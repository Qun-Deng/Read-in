package com.readingagent.modules.ai.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.readingagent.modules.ai.gateway.AiGatewayProperties.ModelPrice;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.TokenUsage;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.UsageSource;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.prompt.Prompt;

class TokenUsageEstimatorAndPricingTest {

    @Test
    void prefersActualProviderUsageWhenPresent() {
        Usage providerUsage = mock(Usage.class);
        when(providerUsage.getPromptTokens()).thenReturn(120);
        when(providerUsage.getCompletionTokens()).thenReturn(45);
        when(providerUsage.getTotalTokens()).thenReturn(165);

        TokenUsage resolved = TokenUsageEstimator.resolveChat(providerUsage, new Prompt("ignored"), "ignored");
        assertThat(resolved.source()).isEqualTo(UsageSource.ACTUAL);
        assertThat(resolved.promptTokens()).isEqualTo(120);
        assertThat(resolved.completionTokens()).isEqualTo(45);
        assertThat(resolved.totalTokens()).isEqualTo(165);
    }

    @Test
    void estimatesWhenProviderReturnsMissingOrZeroUsage() {
        Usage emptyUsage = mock(Usage.class);
        when(emptyUsage.getPromptTokens()).thenReturn(0);
        when(emptyUsage.getCompletionTokens()).thenReturn(0);
        when(emptyUsage.getTotalTokens()).thenReturn(0);

        TokenUsage resolved = TokenUsageEstimator.resolveChat(
                emptyUsage,
                new Prompt("比较《局外人》和《鼠疫》中荒诞的表达"),
                "这两部作品都呈现了人对世界沉默的直面。");

        assertThat(resolved.source()).isEqualTo(UsageSource.ESTIMATED);
        assertThat(resolved.promptTokens()).isGreaterThan(0);
        assertThat(resolved.completionTokens()).isGreaterThan(0);
        assertThat(resolved.totalTokens()).isEqualTo(resolved.promptTokens() + resolved.completionTokens());
    }

    @Test
    void marksUnknownInsteadOfZeroWhenNoUsageAndNoText() {
        TokenUsage resolved = TokenUsageEstimator.resolveChat(null, new Prompt(""), "");
        assertThat(resolved.source()).isEqualTo(UsageSource.UNKNOWN);
        assertThat(resolved.promptTokens()).isNull();
        assertThat(resolved.completionTokens()).isNull();
        assertThat(resolved.totalTokens()).isNull();

        TokenUsage emb = TokenUsageEstimator.resolveEmbedding(null, List.of());
        assertThat(emb.source()).isEqualTo(UsageSource.UNKNOWN);
        assertThat(emb.totalTokens()).isNull();
    }

    @Test
    void calculatesUsdCostForKnownSnapshotAndCustomModelsAndReturnsNullForUnknown() {
        AiGatewayProperties props = new AiGatewayProperties();
        props.setPricing(Map.of("custom-fast", new ModelPrice(new BigDecimal("1.00"), new BigDecimal("2.00"))));
        AiPricingCatalog catalog = new AiPricingCatalog(props);

        TokenUsage usage = new TokenUsage(1000, 500, 1500, UsageSource.ACTUAL);

        // gpt-4o-mini: 0.15/1M input + 0.60/1M output -> 0.00015 + 0.00030 = 0.00045000
        assertThat(catalog.calculateCostUsd("gpt-4o-mini", usage))
                .isEqualByComparingTo(new BigDecimal("0.00045000"));
        // Snapshot suffix matches prefix rule
        assertThat(catalog.calculateCostUsd("gpt-4o-mini-2024-07-18", usage))
                .isEqualByComparingTo(new BigDecimal("0.00045000"));
        // Custom override
        assertThat(catalog.calculateCostUsd("custom-fast", usage))
                .isEqualByComparingTo(new BigDecimal("0.00200000"));
        // Unknown model -> null (never 0)
        assertThat(catalog.calculateCostUsd("mystery-unpriced-model", usage)).isNull();
        // Unknown usage -> null
        assertThat(catalog.calculateCostUsd("gpt-4o-mini", TokenUsage.unknown())).isNull();
    }
}
