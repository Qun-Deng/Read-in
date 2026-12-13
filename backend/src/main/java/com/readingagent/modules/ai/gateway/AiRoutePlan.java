package com.readingagent.modules.ai.gateway;

import java.util.List;
import org.springframework.ai.chat.model.ChatModel;

/**
 * Resolved execution plan produced by the router for one AI Gateway invocation.
 * When {@link ModelEndpoint#byok()} is {@code true}, {@link #fallbacks()} is strictly empty
 * so a reader's personal API key never silently degrades across providers.
 */
public record AiRoutePlan(
        ModelEndpoint primary,
        List<ModelEndpoint> fallbacks) {

    public AiRoutePlan {
        fallbacks = (fallbacks == null || (primary != null && primary.byok()))
                ? List.of()
                : List.copyOf(fallbacks);
    }

    public record ModelEndpoint(
            String provider,
            String model,
            ChatModel chatModel,
            boolean byok,
            boolean forceModelOption) {
    }
}
