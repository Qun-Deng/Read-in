package com.readingagent.modules.ai.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.ResponseFormat;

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
    void tokenizerEstimatesCannotReplaceTheWireEnvelopeOrCompletionLimit() {
        var prompt = new Prompt("章节 abc", OpenAiChatOptions.builder().maxCompletionTokens(67).build());
        var deepseek = BudgetReservations.promptBudget(prompt, "deepseek-flash");
        var openai = BudgetReservations.promptBudget(prompt, "gpt-4o-mini-2024-07-18");
        assertThat(deepseek.estimator()).isEqualTo(TokenUsageEstimator.Estimator.CJK_HEURISTIC);
        assertThat(openai.estimator()).isEqualTo(TokenUsageEstimator.Estimator.O200K_BASE);
        assertThat(deepseek.inputLimit()).isEqualTo(128 + 32 + 10);
        assertThat(deepseek.estimatedInput()).isBetween(1, deepseek.inputLimit() - 1);
        assertThat(openai.estimatedInput()).isBetween(1, openai.inputLimit() - 1);
        assertThat(deepseek.authorizedTokens()).isEqualTo(237);
        assertThat(openai.countedText()).isEqualTo(2);
        assertThat(openai.authorizedTokens()).isEqualTo(229);
        var prices = new AiPricingCatalog();
        assertThat(prices.costForTokens("deepseek-flash", deepseek.inputLimit(), deepseek.outputLimit()))
                .isEqualByComparingTo("0.00013140");
    }

    @Test
    void deepSeekControlsReduceOnlyFramingAndNeverDiscountUtf8OrOutput() {
        var options = OpenAiChatOptions.builder().maxTokens(10)
                .responseFormat(new ResponseFormat(ResponseFormat.Type.JSON_OBJECT, null))
                .extraBody(Map.of("thinking", Map.of("type", "disabled"))).build();
        var prompt = new Prompt(List.of(new org.springframework.ai.chat.messages.SystemMessage("JSON"),
                new org.springframework.ai.chat.messages.UserMessage("中文".repeat(100))), options);
        var hold = BudgetReservations.promptBudget(prompt, "deepseek-flash");
        assertThat(hold.policy()).isEqualTo(BudgetReservations.InputPolicy.DEEPSEEK_UTF8);
        assertThat(hold.inputLimit()).isEqualTo(796).isLessThan(hold.byteEnvelope());
        assertThat(hold.outputLimit()).isEqualTo(10);
        assertThat(hold.countedText()).isNull();
        assertThat(hold.byteEnvelope()).isEqualTo(BudgetReservations.promptBound(prompt));
        var catalog = new AiPricingCatalog();
        assertThat(catalog.costForTokens("deepseek-flash", 42, 8)).isEqualByComparingTo("0.00002220");
        var props = new AiGatewayProperties();
        props.setPricing(Map.of("deepseek-flash", new ModelPrice(BigDecimal.ONE, new BigDecimal("3"))));
        assertThat(new AiPricingCatalog(props).costForTokens("deepseek-flash", hold.inputLimit(), hold.outputLimit()))
                .isEqualByComparingTo("0.000826");
        assertThat(BudgetReservations.promptBudget(prompt, "deepseek-flash-custom").inputLimit())
                .isEqualTo(hold.byteEnvelope());
        for (var defaults : List.of(OpenAiChatOptions.builder().toolNames("lookup").build(),
                OpenAiChatOptions.builder().extraBody(Map.of("thinking", Map.of("type", "enabled"))).build())) {
            var full = BudgetReservations.promptBudget(prompt, "deepseek-flash", defaults);
            assertThat(full.policy()).isEqualTo(BudgetReservations.InputPolicy.FULL_BYTES);
            assertThat(full.inputLimit()).isGreaterThanOrEqualTo(hold.byteEnvelope());
        }
    }

    @Test
    void unknownTemplatesAndUnrecognizedAliasesKeepTheByteEnvelope() {
        var prompt = new Prompt("中文".repeat(100), OpenAiChatOptions.builder().maxTokens(10).build());
        var exact = BudgetReservations.promptBudget(prompt, "gpt-4o");
        assertThat(exact.inputLimit()).isEqualTo(260);
        assertThat(exact.countedText()).isEqualTo(100);
        var template = OpenAiChatOptions.builder().toolNames("lookup").build();
        var uncertain = BudgetReservations.promptBudget(prompt, "gpt-4o", template);
        assertThat(uncertain.countedText()).isNull();
        assertThat(uncertain.inputLimit()).isGreaterThanOrEqualTo(760);
        assertThat(BudgetReservations.promptBudget(prompt, "gpt-4o-custom").inputLimit()).isEqualTo(760);
        assertThat(BudgetReservations.promptBudget(prompt, "deepseek-flash").inputLimit()).isEqualTo(760);
    }

    @Test
    void incompleteReceiptDoesNotFabricateZeroCompletionOrTotal() {
        var usage = mock(Usage.class);
        when(usage.getPromptTokens()).thenReturn(42);
        when(usage.getCompletionTokens()).thenReturn(null);
        when(usage.getTotalTokens()).thenReturn(null);
        var receipt = TokenUsageEstimator.resolveChat(usage, new Prompt("prompt"), "text");
        assertThat(receipt.promptTokens()).isEqualTo(42);
        assertThat(receipt.completionTokens()).isNull();
        assertThat(receipt.totalTokens()).isNull();
        assertThat(new AiPricingCatalog().calculateCostUsd("deepseek-flash", receipt)).isNull();
    }

    @Test
    void positiveFeesRoundUpAndPartialOrNegativePricesAreInvalid() {
        var props = new AiGatewayProperties();
        props.setPricing(Map.of("tiny", new ModelPrice(new BigDecimal("0.001"), BigDecimal.ONE)));
        assertThat(new AiPricingCatalog(props).costForTokens("tiny", 1, 0)).isEqualByComparingTo("0.00000001");
        props.setPricing(Map.of("missing", new ModelPrice()));
        assertThatThrownBy(() -> new AiPricingCatalog(props)).isInstanceOf(IllegalArgumentException.class);
        props.setPricing(Map.of("negative", new ModelPrice(BigDecimal.ONE.negate(), BigDecimal.ZERO)));
        assertThatThrownBy(() -> new AiPricingCatalog(props)).isInstanceOf(IllegalArgumentException.class);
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
