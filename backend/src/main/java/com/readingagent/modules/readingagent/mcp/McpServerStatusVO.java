package com.readingagent.modules.readingagent.mcp;

/**
 * Public status snapshot for one configured external MCP server (never exposes credentials).
 */
public record McpServerStatusVO(
        String key,
        String label,
        String toolName,
        boolean enabled,
        boolean connected,
        int discoveredTools) {
}
