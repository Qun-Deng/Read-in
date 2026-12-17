package com.readingagent.modules.readingagent.mcp;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Configuration properties for external Streamable HTTP MCP servers under {@code readingagent.mcp}.
 */
@Component
@ConfigurationProperties(prefix = "readingagent.mcp")
public class ExternalMcpProperties {
    private boolean enabled = false;
    private long requestTimeoutMs = 12_000L;
    private ServerSpec webSearch = new ServerSpec(true, "http://localhost:3000", "/mcp", "");
    private ServerSpec tavily = new ServerSpec(true, "https://mcp.tavily.com", "/mcp/", "");

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public long getRequestTimeoutMs() {
        return requestTimeoutMs;
    }

    public void setRequestTimeoutMs(long requestTimeoutMs) {
        this.requestTimeoutMs = requestTimeoutMs > 0 ? requestTimeoutMs : 12_000L;
    }

    public ServerSpec getWebSearch() {
        return webSearch;
    }

    public void setWebSearch(ServerSpec webSearch) {
        this.webSearch = webSearch;
    }

    public ServerSpec getTavily() {
        return tavily;
    }

    public void setTavily(ServerSpec tavily) {
        this.tavily = tavily;
    }

    public ServerSpec spec(McpServerKey key) {
        return switch (key) {
            case WEB_SEARCH -> webSearch;
            case TAVILY -> tavily;
        };
    }

    public boolean isServerConfigured(McpServerKey key) {
        if (!enabled) {
            return false;
        }
        ServerSpec spec = spec(key);
        if (spec == null || !spec.isEnabled() || spec.getBaseUrl() == null || spec.getBaseUrl().isBlank()) {
            return false;
        }
        String path=spec.getEndpoint();
        if (path!=null && !path.isBlank() && (!path.matches("/[a-zA-Z0-9_/.-]+")
                || path.contains("//") || path.contains(".."))) return false;
        try {
            var uri=java.net.URI.create(spec.getBaseUrl().strip());
            if (uri.getHost()==null || uri.getUserInfo()!=null || uri.getQuery()!=null || uri.getFragment()!=null
                    || !uri.getPath().matches("/?")) return false;
            String host=uri.getHost().toLowerCase(java.util.Locale.ROOT);
            if (key == McpServerKey.TAVILY) {
                return "https".equalsIgnoreCase(uri.getScheme()) && host.equals("mcp.tavily.com")
                        && (uri.getPort()==-1 || uri.getPort()==443) && spec.getApiKey()!=null
                        && spec.getApiKey().matches("[\\x21-\\x7E]{1,512}");
            }
            return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    && java.util.Set.of("localhost","127.0.0.1","[::1]","mcp-websearch").contains(host);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public static class ServerSpec {
        private boolean enabled = true;
        private String baseUrl = "";
        private String endpoint = "/mcp";
        private String apiKey = "";

        public ServerSpec() {
        }

        public ServerSpec(boolean enabled, String baseUrl, String endpoint, String apiKey) {
            this.enabled = enabled;
            this.baseUrl = baseUrl;
            this.endpoint = endpoint;
            this.apiKey = apiKey;
        }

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

        public String getEndpoint() {
            return endpoint;
        }

        public void setEndpoint(String endpoint) {
            this.endpoint = endpoint;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }
    }
}
