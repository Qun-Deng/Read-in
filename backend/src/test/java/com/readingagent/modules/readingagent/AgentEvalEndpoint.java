package com.readingagent.modules.readingagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Local transport smoke test only. Knows no questions, assertions, sources or reference answers. */
final class AgentEvalEndpoint {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static HttpServer server;

    static String start() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/chat/completions", exchange -> {
                try (exchange) {
                    var request = JSON.readTree(exchange.getRequestBody());
                    String messages = request.path("messages").toString();
                    String text = messages.contains("batches") ? "{\"support\":[],\"retry\":[]}"
                            : messages.contains("shouldStore") ? "{\"shouldStore\":false}" : "离线验证。";
                    boolean stream = request.path("stream").asBoolean();
                    var choice = Map.of("index", 0, "finish_reason", "stop",
                            stream ? "delta" : "message", Map.of("role", "assistant", "content", text));
                    String body = JSON.writeValueAsString(Map.of("id", "smoke", "created", 1,
                            "object", stream ? "chat.completion.chunk" : "chat.completion",
                            "model", request.path("model").asText(), "choices", new Object[] {choice},
                            "usage", Map.of("prompt_tokens", 20, "completion_tokens", 5, "total_tokens", 25)));
                    if (stream) body = "data: " + body + "\n\ndata: [DONE]\n\n";
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", stream ? "text/event-stream" : "application/json");
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            });
            server.start();
            return "http://127.0.0.1:" + server.getAddress().getPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static void stop() {
        if (server != null) server.stop(0);
    }
}
