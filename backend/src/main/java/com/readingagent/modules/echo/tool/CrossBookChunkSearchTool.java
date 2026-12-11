package com.readingagent.modules.echo.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.echo.model.RelatedChunkEvidence;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.retrieval.service.LibraryPassageRetrievalService;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class CrossBookChunkSearchTool
        implements ReadOnlyAgentTool<CrossBookChunkSearchInput, List<RelatedChunkEvidence>> {
    private final LibraryPassageRetrievalService retrievalService;

    public CrossBookChunkSearchTool(
            BookChunkMapper chunkMapper,
            Optional<EmbeddingClient> embeddingClient,
            ObjectMapper objectMapper) {
        this(new LibraryPassageRetrievalService(chunkMapper, embeddingClient, objectMapper));
    }

    @Autowired
    public CrossBookChunkSearchTool(LibraryPassageRetrievalService retrievalService) {
        this.retrievalService = retrievalService;
    }

    @Override
    public List<RelatedChunkEvidence> execute(CrossBookChunkSearchInput input) {
        return retrievalService.search(input.query(), input.sourceBookId(), input.limit()).stream()
                .map(match -> new RelatedChunkEvidence(
                        match.chunkId(),
                        match.bookId(),
                        match.bookTitle(),
                        match.content(),
                        match.anchor()))
                .toList();
    }
}
