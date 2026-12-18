package com.readingagent.modules.ai.gateway;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for the AI Gateway: multi-provider routing, per-model pricing,
 * budget limits, and streaming usage collection.
 */
@ConfigurationProperties(prefix = "ai.gateway")
public class AiGatewayProperties {
    private boolean streamUsageEnabled = true;
    private Routing routing = new Routing();
    private Budget budget = new Budget();
    private Map<String, ModelPrice> pricing = new LinkedHashMap<>();
    private Map<String, ModelCapabilities> capabilities = new LinkedHashMap<>();

    /** Only for structured requests. Null inherits the model setting, not the primary endpoint. */
    public record ModelCapabilities(Boolean jsonObject, Boolean disableThinking) {
        ModelCapabilities overlay(ModelCapabilities override) {
            if (override == null) return this;
            return new ModelCapabilities(override.jsonObject == null ? jsonObject : override.jsonObject,
                    override.disableThinking == null ? disableThinking : override.disableThinking);
        }
    }

    public Map<String, ModelCapabilities> getCapabilities() {
        return capabilities;
    }

    public void setCapabilities(Map<String, ModelCapabilities> capabilities) {
        this.capabilities = capabilities == null ? new LinkedHashMap<>() : capabilities;
    }

    ModelCapabilities capabilitiesFor(String provider, String model) {
        boolean flash = "deepseek-flash".equals(model);
        var defaults = new ModelCapabilities(flash, flash);
        if (model == null || model.isBlank()) return defaults;
        return defaults.overlay(capabilities.get(model)).overlay(capabilities.get(provider + "/" + model));
    }

    public boolean isStreamUsageEnabled() {
        return streamUsageEnabled;
    }

    public void setStreamUsageEnabled(boolean streamUsageEnabled) {
        this.streamUsageEnabled = streamUsageEnabled;
    }

    public Routing getRouting() {
        return routing;
    }

    public void setRouting(Routing routing) {
        this.routing = routing == null ? new Routing() : routing;
    }

    public Budget getBudget() {
        return budget;
    }

    public void setBudget(Budget budget) {
        this.budget = budget == null ? new Budget() : budget;
    }

    public Map<String, ModelPrice> getPricing() {
        return pricing;
    }

    public void setPricing(Map<String, ModelPrice> pricing) {
        this.pricing = pricing == null ? new LinkedHashMap<>() : pricing;
    }

    public static class Routing {
        private boolean enabled = false;
        private Map<String, ProviderConfig> providers = new LinkedHashMap<>();
        private Map<String, RouteRule> routes = new LinkedHashMap<>();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Map<String, ProviderConfig> getProviders() {
            return providers;
        }

        public void setProviders(Map<String, ProviderConfig> providers) {
            this.providers = providers == null ? new LinkedHashMap<>() : providers;
        }

        public Map<String, RouteRule> getRoutes() {
            return routes;
        }

        public void setRoutes(Map<String, RouteRule> routes) {
            this.routes = routes == null ? new LinkedHashMap<>() : routes;
        }
    }

    public static class ProviderConfig {
        private boolean enabled = true;
        private String baseUrl;
        private String apiKey;
        private String completionsPath = "/chat/completions";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getCompletionsPath() {
            return completionsPath;
        }

        public void setCompletionsPath(String completionsPath) {
            this.completionsPath = (completionsPath == null || completionsPath.isBlank())
                    ? "/chat/completions"
                    : completionsPath.trim();
        }
    }

    public static class RouteRule {
        /** Target in "provider/model" format, or just "model" (defaults to "system" provider). */
        private String primary;
        private List<String> fallbacks = new ArrayList<>();

        public String getPrimary() {
            return primary;
        }

        public void setPrimary(String primary) {
            this.primary = primary;
        }

        public List<String> getFallbacks() {
            return fallbacks;
        }

        public void setFallbacks(List<String> fallbacks) {
            this.fallbacks = fallbacks == null ? new ArrayList<>() : fallbacks;
        }
    }

    public static class ModelPrice {
        private BigDecimal inputPerMillionUsd;
        private BigDecimal outputPerMillionUsd;

        public ModelPrice() {
        }

        public ModelPrice(BigDecimal inputPerMillionUsd, BigDecimal outputPerMillionUsd) {
            this.inputPerMillionUsd = inputPerMillionUsd;
            this.outputPerMillionUsd = outputPerMillionUsd;
        }

        public BigDecimal getInputPerMillionUsd() {
            return inputPerMillionUsd;
        }

        public void setInputPerMillionUsd(BigDecimal inputPerMillionUsd) {
            this.inputPerMillionUsd = inputPerMillionUsd;
        }

        public BigDecimal getOutputPerMillionUsd() {
            return outputPerMillionUsd;
        }

        public void setOutputPerMillionUsd(BigDecimal outputPerMillionUsd) {
            this.outputPerMillionUsd = outputPerMillionUsd;
        }
    }

    public static class Budget {
        private BigDecimal platformDailyCostUsdLimit = BigDecimal.ZERO;
        private long platformDailyTokenLimit;

        public BigDecimal getPlatformDailyCostUsdLimit() { return platformDailyCostUsdLimit; }
        public void setPlatformDailyCostUsdLimit(BigDecimal limit) { platformDailyCostUsdLimit = limit; }
        public long getPlatformDailyTokenLimit() { return platformDailyTokenLimit; }
        public void setPlatformDailyTokenLimit(long limit) { platformDailyTokenLimit = limit; }
        private boolean enabled = false;
        private long dailyTokenLimit = 200_000L;
        private BigDecimal dailyCostUsdLimit = new BigDecimal("2.00");
        private BigDecimal monthlyCostUsdLimit = new BigDecimal("20.00");
        private long perRunTokenLimit = 30_000L;
        private BigDecimal perRunCostUsdLimit = new BigDecimal("0.25");
        private boolean byokExempt = true;
        private boolean softDegradeBackground = true;
        private double softDegradeThresholdRatio = 0.80;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getDailyTokenLimit() {
            return dailyTokenLimit;
        }

        public void setDailyTokenLimit(long dailyTokenLimit) {
            this.dailyTokenLimit = Math.max(0L, dailyTokenLimit);
        }

        public BigDecimal getDailyCostUsdLimit() {
            return dailyCostUsdLimit;
        }

        public void setDailyCostUsdLimit(BigDecimal dailyCostUsdLimit) {
            this.dailyCostUsdLimit = dailyCostUsdLimit;
        }

        public BigDecimal getMonthlyCostUsdLimit() {
            return monthlyCostUsdLimit;
        }

        public void setMonthlyCostUsdLimit(BigDecimal monthlyCostUsdLimit) {
            this.monthlyCostUsdLimit = monthlyCostUsdLimit;
        }

        public long getPerRunTokenLimit() {
            return perRunTokenLimit;
        }

        public void setPerRunTokenLimit(long perRunTokenLimit) {
            this.perRunTokenLimit = Math.max(0L, perRunTokenLimit);
        }

        public BigDecimal getPerRunCostUsdLimit() {
            return perRunCostUsdLimit;
        }

        public void setPerRunCostUsdLimit(BigDecimal perRunCostUsdLimit) {
            this.perRunCostUsdLimit = perRunCostUsdLimit;
        }

        public boolean isByokExempt() {
            return byokExempt;
        }

        public void setByokExempt(boolean byokExempt) {
            this.byokExempt = byokExempt;
        }

        public boolean isSoftDegradeBackground() {
            return softDegradeBackground;
        }

        public void setSoftDegradeBackground(boolean softDegradeBackground) {
            this.softDegradeBackground = softDegradeBackground;
        }

        public double getSoftDegradeThresholdRatio() {
            return softDegradeThresholdRatio;
        }

        public void setSoftDegradeThresholdRatio(double softDegradeThresholdRatio) {
            this.softDegradeThresholdRatio = Math.max(0.1, Math.min(1.0, softDegradeThresholdRatio));
        }
    }
}
