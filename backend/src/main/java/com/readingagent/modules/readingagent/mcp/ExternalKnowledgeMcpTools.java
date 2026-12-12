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
 * Curated, spoiler-aware external knowledge tools backed by three Streamable HTTP MCP servers:
 * <ul>
 *   <li>{@code lookup_wikipedia} &rarr; Wikipedia MCP ({@code @cyanheads/wikipedia-mcp-server})</li>
 *   <li>{@code search_web_background} &rarr; Tavily Remote MCP ({@code https://mcp.tavily.com/mcp/})</li>
 *   <li>{@code lookup_open_library} &rarr; Open Library MCP ({@code @cyanheads/openlibrary-mcp-server})</li>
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

    @Tool(name = "lookup_wikipedia",
            description = "Look up historical events, philosophical concepts, geographic places, or author biographies "
                    + "on Wikipedia via MCP. NEVER use this to look up plot summaries or character fates when spoilerGuard is true.")
    public String lookupWikipedia(
            @ToolParam(description = "Encyclopedia search query or exact article title") String query,
            @ToolParam(required = false, description = "Optional mode: SEARCH (default) or ARTICLE") String mode,
            ToolContext toolContext) {
        ResolvedScope scope = AgentToolContextKeys.requireScope(toolContext);
        EvidenceRegistry registry = AgentToolContextKeys.requireRegistry(toolContext);
        if (!scope.allowExternalKnowledge()) {
            return "External Wikipedia lookup is disabled for this turn.";
        }
        String trimmed = query == null ? "" : query.strip();
        if (trimmed.isEmpty()) {
            return "Wikipedia query must not be empty.";
        }
        boolean articleMode = mode != null && "ARTICLE".equalsIgnoreCase(mode.trim());
        List<String> candidates = articleMode
                ? List.of("wikipedia_get_article", "get_article", "wikipedia_search_articles", "search_wikipedia")
                : List.of("wikipedia_search_articles", "search_wikipedia", "wikipedia_get_article", "search");
        Map<String, Object> args = articleMode
                ? Map.of("title", trimmed)
                : Map.of("query", trimmed, "limit", 3);

        Optional<String> result = invoker.callFirstMatchingTool(McpServerKey.WIKIPEDIA, candidates, args);
        if (result.isEmpty()) {
            return "Wikipedia MCP returned no results or is currently unavailable.";
        }
        String clean = sanitize(result.get(), FACT_MAX_CHARS);
        registry.addFact("[外部参考·Wikipedia｜" + truncate(trimmed, 40) + "] " + clean);
        return "Wikipedia lookup saved to external facts: " + truncate(clean, CARD_MAX_CHARS);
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

    @Tool(name = "lookup_open_library",
            description = "Query Open Library via MCP for book metadata, author bibliographies, editions, "
                    + "and related reading recommendations.")
    public String lookupOpenLibrary(
            @ToolParam(description = "Book title, author name, subject, or ISBN") String query,
            @ToolParam(required = false, description = "Optional mode: BOOKS (default) or AUTHORS") String mode,
            ToolContext toolContext) {
        ResolvedScope scope = AgentToolContextKeys.requireScope(toolContext);
        EvidenceRegistry registry = AgentToolContextKeys.requireRegistry(toolContext);
        if (!scope.allowExternalKnowledge()) {
            return "External Open Library lookup is disabled for this turn.";
        }
        String trimmed = query == null ? "" : query.strip();
        if (trimmed.isEmpty()) {
            return "Open Library query must not be empty.";
        }
        boolean authorMode = mode != null && "AUTHORS".equalsIgnoreCase(mode.trim());
        List<String> candidates = authorMode
                ? List.of("openlibrary_search_authors", "search_authors", "openlibrary_search_books")
                : List.of("openlibrary_search_books", "search_books", "get_book_by_title", "search");
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("query", trimmed);
        args.put("limit", 5);

        Optional<String> result = invoker.callFirstMatchingTool(McpServerKey.OPEN_LIBRARY, candidates, args);
        if (result.isEmpty()) {
            return "Open Library MCP returned no results or is currently unavailable.";
        }
        String clean = sanitize(result.get(), FACT_MAX_CHARS);
        registry.addFact("[外部参考·Open Library｜" + truncate(trimmed, 40) + "] " + clean);
        return "Open Library metadata saved to external facts: " + truncate(clean, CARD_MAX_CHARS);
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
