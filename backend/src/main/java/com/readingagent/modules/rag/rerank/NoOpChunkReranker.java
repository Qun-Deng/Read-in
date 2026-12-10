package com.readingagent.modules.rag.rerank;

import com.readingagent.modules.rag.model.RetrievedChunk;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/** Pass-through reranker used when no external cross-encoder endpoint is configured. */
@Component
@ConditionalOnExpression("'${rag.rerank.base-url:}'.isBlank()")
public class NoOpChunkReranker implements ChunkReranker {

    @Override
    public List<RetrievedChunk> rerank(String query, List<RetrievedChunk> candidates, int topK) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        int limit = Math.max(0, Math.min(topK, candidates.size()));
        return List.copyOf(candidates.subList(0, limit));
    }
}
