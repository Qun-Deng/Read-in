package com.readingagent.modules.readingagent.mcp;

/**
 * Supported external knowledge MCP servers for the Reading Agent.
 */
public enum McpServerKey {
    WIKIPEDIA("wikipedia", "Wikipedia 百科", "lookup_wikipedia"),
    TAVILY("tavily", "Tavily 联网搜索", "search_web_background"),
    OPEN_LIBRARY("openLibrary", "Open Library 书目库", "lookup_open_library");

    private final String id;
    private final String label;
    private final String agentToolName;

    McpServerKey(String id, String label, String agentToolName) {
        this.id = id;
        this.label = label;
        this.agentToolName = agentToolName;
    }

    public String id() {
        return id;
    }

    public String label() {
        return label;
    }

    public String agentToolName() {
        return agentToolName;
    }
}
