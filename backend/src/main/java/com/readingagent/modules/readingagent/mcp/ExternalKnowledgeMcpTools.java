package com.readingagent.modules.readingagent.mcp;

import com.readingagent.modules.readingagent.context.EvidenceRegistry;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.tool.AgentToolContextKeys;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * Curated, spoiler-aware external knowledge tools backed by Streamable HTTP MCP servers:
 * <ul>
 *   <li>{@code search_web} &rarr; Open WebSearch multi-engine MCP ({@code Aas-ee/open-webSearch})</li>
 *   <li>{@code search_web_background} &rarr; Tavily Remote MCP ({@code https://mcp.tavily.com/mcp/})</li>
 * </ul>
 *
 * <p>Every tool enforces {@link ResolvedScope#allowExternalKnowledge()} from immutable {@link ToolContext}
 * and records retrieved external snippets into {@link EvidenceRegistry#addFact(String)} clearly separated
 * from verified in-book {@code [C#]/[N#]/[R#]} citations.
 */
@Component
public class ExternalKnowledgeMcpTools {
    private static final int FACT_MAX_CHARS = 900;
    private static final int CARD_MAX_CHARS = 240;

    private final McpToolInvoker invoker;

    public ExternalKnowledgeMcpTools(McpToolInvoker invoker) {
        this.invoker = invoker;
    }

    @Tool(name = "search_web",
            description = "需要核实时代背景、创作背景、历史语境、作者生平、思想流派、书评或公开资料时优先联网搜索。"
                    + "支持 DuckDuckGo、Bing、Baidu 等多引擎结果；防剧透开启时严禁搜索剧情梗概或人物命运。")
    public String searchWeb(
            @ToolParam(description = "Focused web search query") String query,
            @ToolParam(required = false, description = "Optional result limit, default 5") Integer limit,
            ToolContext toolContext) {
        ResolvedScope scope = AgentToolContextKeys.requireScope(toolContext);
        EvidenceRegistry registry = AgentToolContextKeys.requireRegistry(toolContext);
        if (!scope.allowExternalKnowledge()) {
            return "External web search is disabled for this turn.";
        }
        String trimmed = query == null ? "" : query.strip();
        if (trimmed.isEmpty()) {
            return "Web search query must not be empty.";
        }
        int resultLimit = limit == null ? 5 : Math.min(10, Math.max(1, limit));
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("query", trimmed);
        args.put("limit", resultLimit);
        // Keep one blocked engine from hiding the whole search; open-websearch merges the rest.
        args.put("engines", List.of("duckduckgo", "bing", "baidu"));

        Optional<String> result = invoker.callFirstMatchingTool(
                McpServerKey.WEB_SEARCH,
                List.of("search", "webSearch", "search_web"),
                args);
        if (result.isEmpty()) {
            return "Open WebSearch MCP returned no results or is currently unavailable.";
        }
        String clean = sanitize(result.get(), FACT_MAX_CHARS);
        registry.addFact("[外部参考·联网搜索｜" + truncate(trimmed, 40) + "] " + clean);
        return "Web search saved to external facts: " + truncate(clean, CARD_MAX_CHARS);
    }

    @Tool(name = "search_web_background",
            description = "Search the live web via Tavily Remote MCP for contemporary background, book reviews, "
                    + "author interviews, or fact-checking outside the local bookshelf. Avoid plot spoilers when spoilerGuard is true.")
    public String searchWebBackground(
            @ToolParam(description = "Focused web search query") String query,
            @ToolParam(required = false, description = "Optional topic: general (default) or news") String topic,
            ToolContext toolContext) {
        ResolvedScope scope = AgentToolContextKeys.requireScope(toolContext);
        EvidenceRegistry registry = AgentToolContextKeys.requireRegistry(toolContext);
        if (!scope.allowExternalKnowledge()) {
            return "External web search is disabled for this turn.";
        }
        String trimmed = query == null ? "" : query.strip();
        if (trimmed.isEmpty()) {
            return "Web search query must not be empty.";
        }
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("query", trimmed);
        args.put("search_depth", "basic");
        args.put("max_results", 3);
        args.put("include_answer", true);
        if (topic != null && !topic.isBlank()) {
            args.put("topic", topic.trim().toLowerCase());
        }
        Optional<String> result = invoker.callFirstMatchingTool(
                McpServerKey.TAVILY,
                List.of("tavily-search", "tavily_search", "search"),
                args);
        if (result.isEmpty()) {
            return "Tavily Remote MCP returned no results or is not configured.";
        }
        String clean = sanitize(result.get(), FACT_MAX_CHARS);
        registry.addFact("[外部参考·Tavily 联网检索｜" + truncate(trimmed, 40) + "] " + clean);
        return "Tavily web background saved to external facts: " + truncate(clean, CARD_MAX_CHARS);
    }

    private static String sanitize(String raw, int maxChars) {
        String collapsed = raw.replaceAll("\\s+", " ").strip();
        return truncate(collapsed, maxChars);
    }

    private static String truncate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        return text.substring(0, maxChars) + "…";
    }
}
