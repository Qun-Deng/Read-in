package com.readingagent.modules.ai.routing;

import com.readingagent.modules.ai.crypto.ApiKeyEncryptor;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.ai.gateway.AiGatewayProperties;
import com.readingagent.modules.ai.gateway.AiGatewayProperties.ProviderConfig;
import com.readingagent.modules.ai.gateway.AiGatewayProperties.RouteRule;
import com.readingagent.modules.ai.gateway.AiRoutePlan;
import com.readingagent.modules.ai.gateway.AiRoutePlan.ModelEndpoint;
import io.micrometer.observation.ObservationRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class UserAiModelRouter {
    public static final String SYSTEM_PROVIDER = "system";
    public static final String USER_DEEPSEEK_PROVIDER = "user-deepseek";
    private static final Logger log = LoggerFactory.getLogger(UserAiModelRouter.class);

    private final JdbcTemplate jdbc;
    private final ApiKeyEncryptor encryptor;
    private final ObjectProvider<OpenAiChatModel> system;
    private final String baseUrl;
    private final ToolCallingManager toolCallingManager;
    private final ObservationRegistry observationRegistry;
    private final AiGatewayProperties gatewayProperties;
    private final ConcurrentHashMap<String, OpenAiChatModel> providerModelCache = new ConcurrentHashMap<>();

    public UserAiModelRouter(JdbcTemplate jdbc, ApiKeyEncryptor encryptor, ObjectProvider<OpenAiChatModel> system,
                             @Value("${ai.deepseek.base-url:https://api.deepseek.com}") String baseUrl) {
        this(jdbc, encryptor, system, baseUrl, null, null, null);
    }

    public UserAiModelRouter(
            JdbcTemplate jdbc,
            ApiKeyEncryptor encryptor,
            ObjectProvider<OpenAiChatModel> system,
            String baseUrl,
            ObjectProvider<ToolCallingManager> toolCallingManager,
            ObjectProvider<ObservationRegistry> observationRegistry) {
        this(jdbc, encryptor, system, baseUrl, toolCallingManager, observationRegistry, null);
    }

    @Autowired
    public UserAiModelRouter(
            JdbcTemplate jdbc,
            ApiKeyEncryptor encryptor,
            ObjectProvider<OpenAiChatModel> system,
            @Value("${ai.deepseek.base-url:https://api.deepseek.com}") String baseUrl,
            ObjectProvider<ToolCallingManager> toolCallingManager,
            ObjectProvider<ObservationRegistry> observationRegistry,
            ObjectProvider<AiGatewayProperties> gatewayProperties) {
        this.jdbc = jdbc;
        this.encryptor = encryptor;
        this.system = system;
        this.baseUrl = baseUrl;
        this.toolCallingManager = toolCallingManager == null ? null : toolCallingManager.getIfAvailable();
        this.observationRegistry = observationRegistry == null ? null : observationRegistry.getIfAvailable();
        this.gatewayProperties = gatewayProperties == null ? null : gatewayProperties.getIfAvailable();
    }

    public ChatModel resolveChatModel(Long userId) {
        if (userId == null) {
            return system == null ? null : system.getIfAvailable();
        }
        // No credential cache: a rotation or removal applies to the next request.
        return jdbc.query("SELECT chat_model, encrypted_key FROM user_ai_configs WHERE user_id = ?",
                (rs, i) -> buildUserOpenAiModel(rs.getString("chat_model"), encryptor.decrypt(userId,rs.getString("encrypted_key"))),
                userId).stream().findFirst().orElseGet(() -> system == null ? null : system.getIfAvailable());
    }

    /**
     * Resolves a full AI Gateway route plan (primary + ordered fallbacks) for the active user and
     * invocation context. BYOK users always route strictly to their own DeepSeek account with no
     * cross-provider fallback.
     */
    public AiRoutePlan resolveRoute(Long userId, AiCallContext.Snapshot context) {
        if (userId != null && jdbc != null) {
            List<ModelEndpoint> byok = jdbc.query(
                    "SELECT chat_model, encrypted_key FROM user_ai_configs WHERE user_id = ?",
                    (rs, i) -> {
                        String modelName = rs.getString("chat_model");
                        OpenAiChatModel model = buildUserOpenAiModel(
                                modelName, encryptor.decrypt(userId,rs.getString("encrypted_key")));
                        return new ModelEndpoint(USER_DEEPSEEK_PROVIDER, modelName, model, true, false);
                    },
                    userId);
            if (!byok.isEmpty()) {
                return new AiRoutePlan(byok.getFirst(), List.of());
            }
        }

        if (gatewayProperties != null && gatewayProperties.getRouting().isEnabled()) {
            RouteRule rule = matchRouteRule(context);
            if (rule != null) {
                AiRoutePlan configured = buildConfiguredRoute(rule);
                if (configured != null) {
                    return configured;
                }
            }
        }

        ChatModel defaultModel = system == null ? null : system.getIfAvailable();
        if (defaultModel == null) {
            return null;
        }
        return new AiRoutePlan(
                new ModelEndpoint(SYSTEM_PROVIDER, extractDefaultModelName(defaultModel), defaultModel, false, false),
                List.of());
    }

    public boolean hasUserByok(Long userId) {
        if (userId == null || jdbc == null) {
            return false;
        }
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_ai_configs WHERE user_id = ?", Integer.class, userId);
        return count != null && count > 0;
    }

    public Map<String, Map<String, Object>> configuredRoutesSummary() {
        Map<String, Map<String, Object>> summary = new LinkedHashMap<>();
        if (gatewayProperties == null || gatewayProperties.getRouting().getRoutes() == null) {
            return summary;
        }
        gatewayProperties.getRouting().getRoutes().forEach((key, rule) -> {
            if (rule == null) {
                return;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("primary", rule.getPrimary());
            item.put("fallbacks", rule.getFallbacks());
            summary.put(key, item);
        });
        return summary;
    }

    public List<String> configuredProviderNames() {
        List<String> names = new ArrayList<>();
        names.add(SYSTEM_PROVIDER);
        if (gatewayProperties != null && gatewayProperties.getRouting().getProviders() != null) {
            gatewayProperties.getRouting().getProviders().forEach((name, cfg) -> {
                if (cfg != null && cfg.isEnabled()
                        && cfg.getBaseUrl() != null && !cfg.getBaseUrl().isBlank()
                        && cfg.getApiKey() != null && !cfg.getApiKey().isBlank()) {
                    names.add(name);
                }
            });
        }
        return List.copyOf(names);
    }

    OpenAiChatModel buildUserOpenAiModel(String chatModel, String apiKey) {
        return buildOpenAiModel(baseUrl, "/chat/completions", chatModel, apiKey);
    }

    private OpenAiChatModel buildOpenAiModel(String targetBaseUrl, String completionsPath, String chatModel, String apiKey) {
        var api = OpenAiApi.builder()
                .baseUrl(targetBaseUrl)
                .completionsPath(completionsPath)
                .apiKey(apiKey)
                .build();
        var builder = OpenAiChatModel.builder()
                .openAiApi(api)
                .defaultOptions(OpenAiChatOptions.builder().model(chatModel).build());
        if (gatewayProperties!=null && gatewayProperties.getBudget().isEnabled()) {
            builder.retryTemplate(org.springframework.retry.support.RetryTemplate.builder().maxAttempts(1).build());
        }
        if (toolCallingManager != null) {
            builder.toolCallingManager(toolCallingManager);
        }
        if (observationRegistry != null) {
            builder.observationRegistry(observationRegistry);
        }
        return builder.build();
    }

    private RouteRule matchRouteRule(AiCallContext.Snapshot context) {
        Map<String, RouteRule> routes = gatewayProperties.getRouting().getRoutes();
        if (routes == null || routes.isEmpty()) {
            return null;
        }
        AiCallContext.Snapshot ctx = context == null ? AiCallContext.Snapshot.empty() : context;
        String taskPhaseKey = (ctx.taskKind() + ":" + ctx.phase().name()).toLowerCase(Locale.ROOT);
        String phaseKey = ctx.phase().name().toLowerCase(Locale.ROOT);

        RouteRule byTaskPhase = findCaseInsensitive(routes, taskPhaseKey);
        if (byTaskPhase != null) {
            return byTaskPhase;
        }
        RouteRule byPhase = findCaseInsensitive(routes, phaseKey);
        if (byPhase != null) {
            return byPhase;
        }
        return findCaseInsensitive(routes, "default");
    }

    private AiRoutePlan buildConfiguredRoute(RouteRule rule) {
        List<String> specs = new ArrayList<>();
        if (rule.getPrimary() != null && !rule.getPrimary().isBlank()) {
            specs.add(rule.getPrimary());
        }
        if (rule.getFallbacks() != null) {
            specs.addAll(rule.getFallbacks());
        }
        List<ModelEndpoint> resolved = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String spec : specs) {
            ModelEndpoint endpoint = resolveSpec(spec);
            if (endpoint == null) {
                continue;
            }
            String dedupKey = endpoint.provider() + "/" + endpoint.model();
            if (seen.add(dedupKey)) {
                resolved.add(endpoint);
            }
        }
        if (resolved.isEmpty()) {
            return null;
        }
        return new AiRoutePlan(resolved.getFirst(), resolved.subList(1, resolved.size()));
    }

    private ModelEndpoint resolveSpec(String rawSpec) {
        if (rawSpec == null || rawSpec.isBlank()) {
            return null;
        }
        String trimmed = rawSpec.trim();
        String provider;
        String modelName;
        int slash = trimmed.indexOf('/');
        if (slash > 0 && slash < trimmed.length() - 1) {
            provider = trimmed.substring(0, slash).trim().toLowerCase(Locale.ROOT);
            modelName = trimmed.substring(slash + 1).trim();
        } else {
            provider = SYSTEM_PROVIDER;
            modelName = trimmed;
        }

        if (SYSTEM_PROVIDER.equals(provider)) {
            OpenAiChatModel sys = system == null ? null : system.getIfAvailable();
            if (sys == null) {
                return null;
            }
            String effectiveModel = modelName.isBlank() ? extractDefaultModelName(sys) : modelName;
            return new ModelEndpoint(SYSTEM_PROVIDER, effectiveModel, sys, false, !modelName.isBlank());
        }

        ProviderConfig config = findCaseInsensitive(gatewayProperties.getRouting().getProviders(), provider);
        if (config == null || !config.isEnabled()
                || config.getBaseUrl() == null || config.getBaseUrl().isBlank()
                || config.getApiKey() == null || config.getApiKey().isBlank()) {
            log.debug("Gateway provider '{}' is unavailable or missing credentials; skipping target '{}'",
                    provider, rawSpec);
            return null;
        }
        String cacheKey = provider + "|" + config.getBaseUrl().trim() + "|"
                + config.getCompletionsPath() + "|" + modelName + "|" + shortHash(config.getApiKey());
        OpenAiChatModel client = providerModelCache.computeIfAbsent(cacheKey, ignored ->
                buildOpenAiModel(config.getBaseUrl().trim(), config.getCompletionsPath(), modelName, config.getApiKey().trim()));
        return new ModelEndpoint(provider, modelName, client, false, true);
    }

    private static <T> T findCaseInsensitive(Map<String, T> map, String targetKey) {
        if (map == null || targetKey == null) {
            return null;
        }
        T direct = map.get(targetKey);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, T> entry : map.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(targetKey)) {
                return entry.getValue();
            }
        }
        return null;
    }

    public static String extractDefaultModelName(ChatModel model) {
        if (model == null) {
            return "unknown";
        }
        ChatOptions defaults = model.getDefaultOptions();
        if (defaults != null && defaults.getModel() != null && !defaults.getModel().isBlank()) {
            return defaults.getModel();
        }
        return "system-default";
    }

    private static String shortHash(String secret) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            return String.valueOf(secret.hashCode());
        }
    }
}
