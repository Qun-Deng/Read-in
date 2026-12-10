package com.readingagent.modules.rag.rerank;

import com.readingagent.modules.rag.model.RetrievedChunk;
import java.util.List;

/** Optional second-stage reranker applied after hybrid RRF candidate retrieval. */
public interface ChunkReranker {

    List<RetrievedChunk> rerank(String query, List<RetrievedChunk> candidates, int topK);
}
