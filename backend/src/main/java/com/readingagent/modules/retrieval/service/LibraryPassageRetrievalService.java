package com.readingagent.modules.retrieval.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.CrossBookChunkRow;
import com.readingagent.modules.cache.QueryEmbeddingCache;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.retrieval.model.PassageMatch;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Shared library-wide and cross-book passage retrieval service.
 * Decouples assistant/agent tools from the echo module while supporting hybrid vector + lexical
 * search (PGroonga when available, pg_trgm fallback otherwise) and lexical-only degradation.
 */
@Service
public class LibraryPassageRetrievalService {
    private static final Logger log = LoggerFactory.getLogger(LibraryPassageRetrievalService.class);
    private static final int VECTOR_DIMENSIONS = 1536;

    private final BookChunkMapper chunkMapper;
    private final Optional<EmbeddingClient> embeddingClient;
    private final ObjectMapper objectMapper;
    private final LexicalSearchCapability lexicalCapability;
    private final QueryEmbeddingCache queryEmbeddingCache;

    public LibraryPassageRetrievalService(
            BookChunkMapper chunkMapper,
            Optional<EmbeddingClient> embeddingClient,
            ObjectMapper objectMapper) {
        this(chunkMapper, embeddingClient, objectMapper, LexicalSearchCapability.fixed(false), Optional.empty());
    }

    public LibraryPassageRetrievalService(
            BookChunkMapper chunkMapper,
            Optional<EmbeddingClient> embeddingClient,
            ObjectMapper objectMapper,
            LexicalSearchCapability lexicalCapability) {
        this(chunkMapper, embeddingClient, objectMapper, lexicalCapability, Optional.empty());
    }

    @Autowired
    public LibraryPassageRetrievalService(
            BookChunkMapper chunkMapper,
            Optional<EmbeddingClient> embeddingClient,
            ObjectMapper objectMapper,
            LexicalSearchCapability lexicalCapability,
            Optional<QueryEmbeddingCache> queryEmbeddingCache) {
        this.chunkMapper = chunkMapper;
        this.embeddingClient = embeddingClient == null ? Optional.empty() : embeddingClient;
        this.objectMapper = objectMapper;
        this.lexicalCapability = lexicalCapability == null
                ? LexicalSearchCapability.fixed(false)
                : lexicalCapability;
        this.queryEmbeddingCache = queryEmbeddingCache == null ? null : queryEmbeddingCache.orElse(null);
    }

    /**
     * Searches passages across the current user's indexed books, optionally excluding one book.
     */
    public List<PassageMatch> search(String rawQuery, Long excludeBookId, int limit) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        String query = rawQuery == null ? "" : rawQuery.trim();
        if (query.isBlank()) {
            return List.of();
        }
        if (limit < 1 || limit > 20) {
            throw new BusinessException("Passage retrieval limit must be between 1 and 20");
        }
        boolean usePgroonga = lexicalCapability.isPgroongaAvailable();
        // A successful but incompatible embedding would otherwise make an entire
        // lexical-only shelf disappear from the hybrid search.
        if (chunkMapper.onlyLexicalBooks(userId, excludeBookId)) {
            return mapRows(lexicalSearch(userId, excludeBookId, query, limit, usePgroonga));
        }
        EmbeddingClient client = embeddingClient
                .orElseThrow(() -> new BusinessException(503, "Embedding model is not configured"));
        String vectorJson;
        try {
            if (queryEmbeddingCache != null) {
                vectorJson = queryEmbeddingCache.embedQueryVectorJson(client, query);
            } else {
                List<float[]> vectors = client.embed(List.of(EmbeddingClient.queryText(client, query)));
                if (vectors.size() != 1 || vectors.getFirst().length != VECTOR_DIMENSIONS) {
                    throw new IllegalStateException("Expected one 1536-dimensional query embedding");
                }
                vectorJson = vectorJson(vectors.getFirst());
            }
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            log.warn("Cross-book query embedding failed, falling back to lexical search: {}",
                    exception.getClass().getSimpleName());
            return mapRows(lexicalSearch(userId, excludeBookId, query, limit, usePgroonga));
        }
        String pgroongaQuery = usePgroonga ? PgroongaQuerySanitizer.toQuery(query) : "";
        List<CrossBookChunkRow> rows = usePgroonga && !pgroongaQuery.isEmpty()
                ? chunkMapper.retrieveCrossBookPgroonga(
                        userId, excludeBookId, query, pgroongaQuery, vectorJson, client.modelName(), limit)
                : chunkMapper.retrieveCrossBook(
                        userId, excludeBookId, query, vectorJson, client.modelName(), limit);
        return mapRows(rows);
    }

    private List<CrossBookChunkRow> lexicalSearch(
            Long userId, Long excludeBookId, String query, int limit, boolean usePgroonga) {
        if (usePgroonga) {
            String pgroongaQuery = lexicalCapability.lexicalPassageQuery(query);
            if (!pgroongaQuery.isEmpty()) {
                return chunkMapper.retrieveCrossBookPgroongaLexical(
                        userId, excludeBookId, query, pgroongaQuery, limit);
            }
        }
        return chunkMapper.retrieveCrossBookLexical(userId, excludeBookId, query, limit);
    }

    private List<PassageMatch> mapRows(List<CrossBookChunkRow> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.stream()
                .map(row -> new PassageMatch(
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
                throw new IllegalStateException("Query embedding contains a non-finite value");
            }
            nonzero |= value != 0;
        }
        if (!nonzero) {
            throw new IllegalStateException("Query embedding must be nonzero for cosine search");
        }
        try {
            return objectMapper.writeValueAsString(vector);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize query embedding", exception);
        }
    }

    private SourceAnchor anchor(String json) {
        try {
            return objectMapper.readValue(json, SourceAnchor.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to read source anchor", exception);
        }
    }
}
