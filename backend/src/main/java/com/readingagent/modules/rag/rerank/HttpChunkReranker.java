package com.readingagent.modules.rag.rerank;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.readingagent.modules.rag.model.RetrievedChunk;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Calls a Cohere/Jina/TEI-compatible /rerank HTTP endpoint when {@code rag.rerank.base-url} is set.
 * Falls back gracefully to the RRF candidate order on timeout or provider error.
 */
@Component
@ConditionalOnExpression("!'${rag.rerank.base-url:}'.isBlank()")
public class HttpChunkReranker implements ChunkReranker {
    private static final Logger log = LoggerFactory.getLogger(HttpChunkReranker.class);

    private final RestClient restClient;
    private final String model;
    @Value("${rag.rerank.strict:false}")
    private boolean strict;

    public HttpChunkReranker(
            @Value("${rag.rerank.base-url}") String baseUrl,
            @Value("${rag.rerank.api-key:}") String apiKey,
            @Value("${rag.rerank.model:BAAI/bge-reranker-v2-m3}") String model,
            @Value("${rag.rerank.timeout-ms:5000}") long timeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        int boundedTimeout = (int) Math.max(500L, Math.min(timeoutMs, 30_000L));
        factory.setConnectTimeout(Duration.ofMillis(boundedTimeout));
        factory.setReadTimeout(Duration.ofMillis(boundedTimeout));
        RestClient.Builder builder = RestClient.builder()
                .baseUrl(baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl)
                .requestFactory(factory);
        if (apiKey != null && !apiKey.isBlank()) {
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey.trim());
        }
        this.restClient = builder.build();
        this.model = model;
    }

    @Override
    public List<RetrievedChunk> rerank(String query, List<RetrievedChunk> candidates, int topK) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        int limit = Math.max(1, Math.min(topK, candidates.size()));
        if (candidates.size() <= 1 || query == null || query.isBlank()) {
            return List.copyOf(candidates.subList(0, limit));
        }
        try {
            Map<String, Object> body = Map.of(
                    "model", model,
                    "query", query,
                    "documents", candidates.stream().map(RetrievedChunk::content).toList(),
                    "top_n", limit);
            RerankResponse response = restClient.post()
                    .uri("/rerank")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(RerankResponse.class);
            if (response == null || response.results() == null || response.results().isEmpty()) {
                if (strict) throw new IllegalStateException("Empty rerank result");
                return List.copyOf(candidates.subList(0, limit));
            }
            List<RetrievedChunk> ordered = new ArrayList<>(limit);
            Set<Integer> seen = new LinkedHashSet<>();
            for (RerankItem item : response.results()) {
                if (item != null && item.index() >= 0 && item.index() < candidates.size() && seen.add(item.index())) {
                    ordered.add(candidates.get(item.index()));
                    if (ordered.size() >= limit) {
                        break;
                    }
                }
            }
            if (strict && ordered.size() != limit) throw new IllegalStateException("Incomplete rerank result");
            return ordered.isEmpty() ? List.copyOf(candidates.subList(0, limit)) : List.copyOf(ordered);
        } catch (RuntimeException exception) {
            if (strict) throw exception;
            log.warn("Reranker call failed; falling back to hybrid RRF order: {}", exception.getMessage());
            return List.copyOf(candidates.subList(0, limit));
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RerankResponse(List<RerankItem> results) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RerankItem(int index, double relevance_score) {
    }
}
