package com.readingagent.modules.readingagent.mcp;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.annotation.PreDestroy;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Lazy, fault-isolated Streamable HTTP MCP client manager for Open WebSearch and Tavily Remote.
 *
 * <p>Connections are established lazily on first tool call so unstarted sidecars or missing optional keys
 * never prevent Spring Boot from starting. Stale remote sessions trigger a single clean reconnect.
 */
@Component
public class StreamableHttpMcpClientManager implements McpToolInvoker {
    private static final Logger log = LoggerFactory.getLogger(StreamableHttpMcpClientManager.class);
    private static final int MAX_RESULT_CHARS = 1800;

    private final ExternalMcpProperties properties;
    private final Map<McpServerKey, ClientHandle> handles = new ConcurrentHashMap<>();
    private final Map<McpServerKey, Object> locks = new EnumMap<>(McpServerKey.class);

    public StreamableHttpMcpClientManager(ExternalMcpProperties properties) {
        this.properties = properties;
        for (McpServerKey key : McpServerKey.values()) {
            locks.put(key, new Object());
        }
    }

    @Override
    public boolean isAvailable(McpServerKey server) {
        return server != null && properties.isServerConfigured(server);
    }

    @Override
    public boolean hasAnyAvailable() {
        for (McpServerKey key : McpServerKey.values()) {
            if (isAvailable(key)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public List<McpServerStatusVO> status() {
        List<McpServerStatusVO> list = new ArrayList<>();
        for (McpServerKey key : McpServerKey.values()) {
            boolean enabled = isAvailable(key);
            ClientHandle handle = handles.get(key);
            list.add(new McpServerStatusVO(
                    key.id(),
                    key.label(),
                    key.agentToolName(),
                    enabled,
                    handle != null,
                    handle == null ? 0 : handle.toolNames().size()));
        }
        return List.copyOf(list);
    }

    @Override
    public Optional<String> callFirstMatchingTool(
            McpServerKey server,
            List<String> preferredToolNames,
            Map<String, Object> arguments) {
        if (!isAvailable(server)) {
            return Optional.empty();
        }
        for (int attempt = 1; attempt <= 2; attempt++) {
            if (Thread.currentThread().isInterrupted()) return Optional.empty();
            ClientHandle handle = null;
            try {
                handle = getOrConnect(server);
                if (handle == null) {
                    return Optional.empty();
                }
                String resolvedTool = resolveToolName(handle.toolNames(), preferredToolNames);
                if (resolvedTool == null) {
                    log.warn("MCP server {} has no matching allowed tool",server.id());
                    return Optional.empty();
                }
                McpSchema.CallToolResult result = handle.client().callTool(
                        new McpSchema.CallToolRequest(resolvedTool, arguments == null ? Map.of() : arguments));
                if (result == null) {
                    return Optional.empty();
                }
                if (Boolean.TRUE.equals(result.isError())) {
                    log.warn("MCP server {} tool {} returned error result", server.id(), resolvedTool);
                    return Optional.empty();
                }
                String text = extractText(result);
                return text.isBlank() ? Optional.empty() : Optional.of(truncate(text, MAX_RESULT_CHARS));
            } catch (RuntimeException exception) {
                log.warn("MCP server {} invocation failed (attempt {}): {}",
                        server.id(), attempt, exception.getClass().getSimpleName());
                if (handle != null) closeHandle(server, handle);
            }
        }
        return Optional.empty();
    }

    private ClientHandle getOrConnect(McpServerKey server) {
        ClientHandle existing = handles.get(server);
        if (existing != null) {
            return existing;
        }
        synchronized (locks.get(server)) {
            existing = handles.get(server);
            if (existing != null) {
                return existing;
            }
            ExternalMcpProperties.ServerSpec spec = properties.spec(server);
            if (spec == null || !properties.isServerConfigured(server)) {
                return null;
            }
            McpSyncClient client = createClient(server, spec);
            try {
                client.initialize();
                McpSchema.ListToolsResult listed = client.listTools();
                Set<String> names = new LinkedHashSet<>();
                if (listed != null && listed.tools() != null) {
                    for (McpSchema.Tool tool : listed.tools()) {
                        if (tool != null && tool.name() != null && !tool.name().isBlank()) {
                            names.add(tool.name());
                        }
                    }
                }
                ClientHandle created = new ClientHandle(client, Set.copyOf(names));
                handles.put(server, created);
                log.info("Connected to MCP server {} via Streamable HTTP ({} tools discovered)",
                        server.id(), names.size());
                return created;
            } catch (RuntimeException exception) {
                closeQuietly(client);
                throw exception;
            }
        }
    }

    McpSyncClient createClient(McpServerKey server, ExternalMcpProperties.ServerSpec spec) {
        var transportBuilder = HttpClientStreamableHttpTransport
                .builder(spec.getBaseUrl().trim())
                .endpoint(resolveEndpoint(server, spec))
                .customizeClient(builder -> builder.followRedirects(HttpClient.Redirect.NEVER));
        if (server == McpServerKey.TAVILY) {
            transportBuilder.customizeRequest(request -> request.setHeader("Authorization", "Bearer " + spec.getApiKey()));
        }
        return McpClient.sync(transportBuilder.build())
                .clientInfo(new McpSchema.Implementation("read-in-agent", "1.0.0"))
                .requestTimeout(Duration.ofMillis(properties.getRequestTimeoutMs()))
                .build();
    }

    static String resolveEndpoint(McpServerKey server, ExternalMcpProperties.ServerSpec spec) {
        String rawEndpoint = spec.getEndpoint() == null || spec.getEndpoint().isBlank()
                ? "/mcp" : spec.getEndpoint().trim();
        return rawEndpoint;
    }

    static String resolveToolName(Set<String> discovered, List<String> preferred) {
        if (discovered == null || discovered.isEmpty() || preferred == null || preferred.isEmpty()) {
            return null;
        }
        for (String candidate : preferred) {
            if (discovered.contains(candidate)) {
                return candidate;
            }
        }
        for (String candidate : preferred) {
            String normalizedCandidate = candidate.toLowerCase(java.util.Locale.ROOT).replace('-', '_');
            for (String tool : discovered) {
                if (tool.toLowerCase(java.util.Locale.ROOT).replace('-', '_').equals(normalizedCandidate)) {
                    return tool;
                }
            }
        }
        return null;
    }

    private static String extractText(McpSchema.CallToolResult result) {
        if (result.content() == null || result.content().isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (McpSchema.Content content : result.content()) {
            if (content instanceof McpSchema.TextContent textContent && textContent.text() != null) {
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                sb.append(truncate(textContent.text(),MAX_RESULT_CHARS).strip());
                if (sb.length()>=MAX_RESULT_CHARS) break;
            }
        }
        return sb.toString().strip();
    }

    private void closeHandle(McpServerKey server, ClientHandle failed) {
        synchronized (locks.get(server)) {
            if (handles.get(server) != failed) return;
            handles.remove(server);
        }
        closeQuietly(failed.client());
    }

    private static void closeQuietly(McpSyncClient client) {
        try {
            client.closeGracefully();
        } catch (RuntimeException ignored) {
            try {
                client.close();
            } catch (RuntimeException ignoredAgain) {
                // Ignore shutdown errors.
            }
        }
    }

    private static String truncate(String text, int maxChars) {
        if (text.length() <= maxChars) {
            return text;
        }
        return text.substring(0, maxChars) + "…";
    }

    @PreDestroy
    public void shutdown() {
        for (McpServerKey key : McpServerKey.values()) {
            ClientHandle handle = handles.get(key);
            if (handle != null) closeHandle(key, handle);
        }
    }

    private record ClientHandle(McpSyncClient client, Set<String> toolNames) {
    }
}
