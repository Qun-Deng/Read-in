package com.readingagent.modules.readingagent.mcp;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Abstraction for invoking curated tools on configured external MCP servers.
 */
public interface McpToolInvoker {

    boolean isAvailable(McpServerKey server);

    boolean hasAnyAvailable();

    List<McpServerStatusVO> status();

    Optional<String> callFirstMatchingTool(
            McpServerKey server,
            List<String> preferredToolNames,
            Map<String, Object> arguments);
}
