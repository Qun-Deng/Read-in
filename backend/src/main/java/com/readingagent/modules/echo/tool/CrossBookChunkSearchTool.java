package com.readingagent.modules.echo.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.echo.model.RelatedChunkEvidence;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class CrossBookChunkSearchTool
        implements ReadOnlyAgentTool<CrossBookChunkSearchInput, List<RelatedChunkEvidence>> {
    private static final Logger log = LoggerFactory.getLogger(CrossBookChunkSearchTool.class);
    private static final int VECTOR_DIMENSIONS = 1536;

    private final BookChunkMapper chunkMapper;
    private final Optional<EmbeddingClient> embeddingClient;
    private final ObjectMapper objectMapper;

    public CrossBookChunkSearchTool(
            BookChunkMapper chunkMapper,
            Optional<EmbeddingClient> embeddingClient,
            ObjectMapper objectMapper) {
        this.chunkMapper = chunkMapper;
        this.embeddingClient = embeddingClient;
        this.objectMapper = objectMapper;
    }

    @Override
    public List<RelatedChunkEvidence> execute(CrossBookChunkSearchInput input) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        String query = input.query() == null ? "" : input.query().trim();
        if (query.isBlank()) {
            return List.of();
        }
        if (input.limit() < 1 || input.limit() > 20) {
            throw new BusinessException("Echo chunk limit must be between 1 and 20");
        }
        EmbeddingClient client = embeddingClient
                .orElseThrow(() -> new BusinessException(503, "Embedding model is not configured"));
        List<float[]> vectors;
        try {
            vectors = client.embed(List.of(EmbeddingClient.queryText(client, query)));
        } catch (RuntimeException exception) {
            log.warn("Cross-book query embedding failed, falling back to lexical search: {}",
                    exception.getClass().getSimpleName());
            return mapRows(chunkMapper.retrieveCrossBookLexical(
                    userId, input.sourceBookId(), query, input.limit()));
        }
        if (vectors.size() != 1 || vectors.getFirst().length != VECTOR_DIMENSIONS) {
            throw new IllegalStateException("Expected one 1536-dimensional Echo embedding");
        }
        return mapRows(chunkMapper.retrieveCrossBook(
                userId,
                input.sourceBookId(),
                query,
                vectorJson(vectors.getFirst()),
                client.modelName(),
                input.limit()));
    }

    private List<RelatedChunkEvidence> mapRows(List<com.readingagent.modules.agent.tool.CrossBookChunkRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.stream()
                .map(row -> new RelatedChunkEvidence(
                        row.chunkId(),
                        row.bookId(),
                        row.bookTitle(),
                        row.content(),
                        anchor(row.anchorJson())))
                .toList();
    }

    private String vectorJson(float[] vector) {
        boolean nonzero = false;
        for (float value : vector) {
            if (!Float.isFinite(value)) {
                throw new IllegalStateException("Echo embedding contains a non-finite value");
            }
            nonzero |= value != 0;
        }
        if (!nonzero) {
            throw new IllegalStateException("Echo embedding must be nonzero for cosine search");
        }
        try {
            return objectMapper.writeValueAsString(vector);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize Echo embedding", exception);
        }
    }

    private SourceAnchor anchor(String json) {
        try {
            return objectMapper.readValue(json, SourceAnchor.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to read Echo source anchor", exception);
        }
    }
}
