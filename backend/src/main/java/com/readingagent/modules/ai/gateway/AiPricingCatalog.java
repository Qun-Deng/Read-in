package com.readingagent.modules.ai.gateway;

import com.readingagent.modules.ai.gateway.TokenUsageEstimator.TokenUsage;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.UsageSource;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Per-model USD pricing catalog (per 1M tokens) combining built-in defaults with
 * {@code ai.gateway.pricing.*} overrides. Returns {@code null} cost for unknown models
 * or unknown usage rather than fabricating zero spend.
 */
@Component
public class AiPricingCatalog {
    private static final BigDecimal ONE_MILLION = new BigDecimal("1000000");
    private static final int COST_SCALE = 8;

    public record PriceRate(BigDecimal inputPerMillionUsd, BigDecimal outputPerMillionUsd) {
    }

    private final Map<String, PriceRate> rates;

    public AiPricingCatalog() {
        this(new AiGatewayProperties());
    }

    @Autowired
    public AiPricingCatalog(AiGatewayProperties properties) {
        Map<String, PriceRate> merged = new LinkedHashMap<>(defaultRates());
        if (properties != null && properties.getPricing() != null) {
            properties.getPricing().forEach((model, price) -> {
                if (model != null && !model.isBlank() && price != null
                        && price.getInputPerMillionUsd() != null && price.getOutputPerMillionUsd() != null) {
                    merged.put(normalize(model), new PriceRate(
                            price.getInputPerMillionUsd(),
                            price.getOutputPerMillionUsd()));
                }
            });
        }
        this.rates = Map.copyOf(merged);
    }

    public Optional<PriceRate> resolve(String model) {
        if (model == null || model.isBlank()) {
            return Optional.empty();
        }
        String key = normalize(model);
        PriceRate exact = rates.get(key);
        if (exact != null) {
            return Optional.of(exact);
        }
        // Longest prefix match handles dated model snapshots such as gpt-4o-mini-2024-07-18.
        String bestPrefix = null;
        PriceRate bestRate = null;
        for (Map.Entry<String, PriceRate> entry : rates.entrySet()) {
            String candidate = entry.getKey();
            if (key.startsWith(candidate)
                    && (key.length() == candidate.length()
                        || key.charAt(candidate.length()) == '-'
                        || key.charAt(candidate.length()) == ':'
                        || key.charAt(candidate.length()) == '/')) {
                if (bestPrefix == null || candidate.length() > bestPrefix.length()) {
                    bestPrefix = candidate;
                    bestRate = entry.getValue();
                }
            }
        }
        return Optional.ofNullable(bestRate);
    }

    public BigDecimal calculateCostUsd(String model, TokenUsage usage) {
        if (usage == null || usage.source() == UsageSource.UNKNOWN) {
            return null;
        }
        Optional<PriceRate> rateOpt = resolve(model);
        if (rateOpt.isEmpty()) {
            return null;
        }
        PriceRate rate = rateOpt.get();
        long prompt = usage.promptTokens() == null ? 0L : usage.promptTokens();
        long completion = usage.completionTokens() == null ? 0L : usage.completionTokens();
        BigDecimal inputCost = BigDecimal.valueOf(prompt).multiply(rate.inputPerMillionUsd());
        BigDecimal outputCost = BigDecimal.valueOf(completion).multiply(rate.outputPerMillionUsd());
        return inputCost.add(outputCost).divide(ONE_MILLION, COST_SCALE, RoundingMode.HALF_UP);
    }

    private static Map<String, PriceRate> defaultRates() {
        Map<String, PriceRate> map = new LinkedHashMap<>();
        // OpenAI chat models
        map.put("gpt-4o-mini", rate("0.15", "0.60"));
        map.put("gpt-4o", rate("2.50", "10.00"));
        map.put("gpt-4.1-nano", rate("0.10", "0.40"));
        map.put("gpt-4.1-mini", rate("0.40", "1.60"));
        map.put("gpt-4.1", rate("2.00", "8.00"));
        // DeepSeek chat models
        map.put("deepseek-chat", rate("0.27", "1.10"));
        map.put("deepseek-reasoner", rate("0.55", "2.19"));
        map.put("deepseek-flash", rate("0.14", "0.28"));
        map.put("deepseek-v4-pro", rate("0.55", "2.19"));
        // Embeddings
        map.put("text-embedding-3-small", rate("0.02", "0.00"));
        map.put("text-embedding-3-large", rate("0.13", "0.00"));
        map.put("text-embedding-ada-002", rate("0.10", "0.00"));
        // Local self-hosted embedding models
        map.put("baai/bge-base-zh-v1.5", rate("0.00", "0.00"));
        map.put("baai/bge-m3", rate("0.00", "0.00"));
        return map;
    }

    private static PriceRate rate(String input, String output) {
        return new PriceRate(new BigDecimal(input), new BigDecimal(output));
    }

    private static String normalize(String model) {
        return model.trim().toLowerCase(Locale.ROOT);
    }
}
