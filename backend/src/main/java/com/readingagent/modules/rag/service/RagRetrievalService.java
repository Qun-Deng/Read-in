package com.readingagent.modules.rag.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.book.mapper.BookMapper;
import com.readingagent.modules.book.model.entity.Book;
import com.readingagent.modules.cache.ChapterChunkCache;
import com.readingagent.modules.cache.QueryEmbeddingCache;
import com.readingagent.modules.pipeline.chunk.entity.BookChunk;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.pipeline.indexing.ChunkIndexWriter;
import com.readingagent.modules.pipeline.job.entity.ParseJob;
import com.readingagent.modules.pipeline.job.mapper.ParseJobMapper;
import com.readingagent.modules.pipeline.job.model.ParseJobStatus;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.model.RetrievedChunk;
import com.readingagent.modules.rag.rerank.ChunkReranker;
import com.readingagent.modules.rag.rerank.PassageRanker;
import com.readingagent.modules.rag.rerank.EvidencePlan;
import com.readingagent.modules.retrieval.service.PgroongaQuerySanitizer;
import com.readingagent.modules.rag.rerank.NoOpChunkReranker;
import com.readingagent.modules.retrieval.service.LexicalSearchCapability;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class RagRetrievalService {
    private static final Logger log = LoggerFactory.getLogger(RagRetrievalService.class);
    private static final int MAX_MATCHES = 20;
    // V5 stores embeddings in a fixed vector(1536) column.
    private static final int VECTOR_DIMENSIONS = 1536;

    private final BookMapper bookMapper;
    private final ParseJobMapper jobMapper;
    private final BookChunkMapper chunkMapper;
    private final Optional<EmbeddingClient> embeddingClient;
    private final ObjectMapper objectMapper;
    private final ChunkReranker reranker;
    private final LexicalSearchCapability lexicalCapability;
    private final QueryEmbeddingCache queryEmbeddingCache;
    private final ChapterChunkCache chapterChunkCache;
    @org.springframework.beans.factory.annotation.Value("${retrieval.multi-stage:false}")
    private boolean multiStage;
    @org.springframework.beans.factory.annotation.Value("${retrieval.multi-query:false}")
    private boolean multiQuery;
    @org.springframework.beans.factory.annotation.Value("${retrieval.child-windows:false}")
    private boolean childWindows;
    @org.springframework.beans.factory.annotation.Value("${retrieval.independent-needs:false}")
    private boolean independentNeeds;
    @org.springframework.beans.factory.annotation.Value("${retrieval.parent-context:false}")
    private boolean parentContext;

    public boolean independentNeedsEnabled() { return independentNeeds; }
    public boolean parentContextEnabled() { return parentContext; }

    /** Preload only for an authorized, ready index. The normal query path still handles cache misses. */
    public void warmQueries(long bookId, List<String> queries) {
        if (queries.size()<2 || queryEmbeddingCache==null || embeddingClient.isEmpty()) return;
        long user=currentUserId();
        requireOwnedBook(user,bookId);
        var job=requireReadyIndex(user,bookId);
        if (!embeddingClient.get().modelName().equals(job.getEmbeddingModel())) return;
        try {
            queryEmbeddingCache.embedQueries(embeddingClient.get(),queries);
        } catch (RuntimeException ex) {
            log.debug("Query batch unavailable: {}",ex.getClass().getSimpleName());
        }
    }

    public boolean multiQueryEnabled() { return multiQuery; }

    public boolean multiStageEnabled() {
        return multiStage;
    }

    public RagRetrievalService(BookMapper bookMapper, ParseJobMapper jobMapper,
                               BookChunkMapper chunkMapper, Optional<EmbeddingClient> embeddingClient,
                               ObjectMapper objectMapper) {
        this(bookMapper, jobMapper, chunkMapper, embeddingClient, objectMapper,
                new NoOpChunkReranker(), LexicalSearchCapability.fixed(false), null, null);
    }

    public RagRetrievalService(BookMapper bookMapper, ParseJobMapper jobMapper,
                               BookChunkMapper chunkMapper, Optional<EmbeddingClient> embeddingClient,
                               ObjectMapper objectMapper, ChunkReranker reranker) {
        this(bookMapper, jobMapper, chunkMapper, embeddingClient, objectMapper,
                reranker, LexicalSearchCapability.fixed(false), null, null);
    }

    public RagRetrievalService(BookMapper bookMapper, ParseJobMapper jobMapper,
                               BookChunkMapper chunkMapper, Optional<EmbeddingClient> embeddingClient,
                               ObjectMapper objectMapper, ChunkReranker reranker,
                               Optional<LexicalSearchCapability> lexicalCapability) {
        this(bookMapper, jobMapper, chunkMapper, embeddingClient, objectMapper,
                reranker, lexicalCapability == null ? LexicalSearchCapability.fixed(false)
                        : lexicalCapability.orElseGet(() -> LexicalSearchCapability.fixed(false)),
                null, null);
    }

    @Autowired
    public RagRetrievalService(BookMapper bookMapper, ParseJobMapper jobMapper,
                               BookChunkMapper chunkMapper, Optional<EmbeddingClient> embeddingClient,
                               ObjectMapper objectMapper, ChunkReranker reranker,
                               Optional<LexicalSearchCapability> lexicalCapability,
                               Optional<QueryEmbeddingCache> queryEmbeddingCache,
                               Optional<ChapterChunkCache> chapterChunkCache) {
        this(bookMapper, jobMapper, chunkMapper, embeddingClient, objectMapper,
                reranker,
                lexicalCapability == null ? LexicalSearchCapability.fixed(false)
                        : lexicalCapability.orElseGet(() -> LexicalSearchCapability.fixed(false)),
                queryEmbeddingCache == null ? null : queryEmbeddingCache.orElse(null),
                chapterChunkCache == null ? null : chapterChunkCache.orElse(null));
    }

    private RagRetrievalService(BookMapper bookMapper, ParseJobMapper jobMapper,
                                BookChunkMapper chunkMapper, Optional<EmbeddingClient> embeddingClient,
                                ObjectMapper objectMapper, ChunkReranker reranker,
                                LexicalSearchCapability lexicalCapability,
                                QueryEmbeddingCache queryEmbeddingCache,
                                ChapterChunkCache chapterChunkCache) {
        this.bookMapper = bookMapper;
        this.jobMapper = jobMapper;
        this.chunkMapper = chunkMapper;
        this.embeddingClient = embeddingClient;
        this.objectMapper = objectMapper;
        this.reranker = reranker;
        this.lexicalCapability = lexicalCapability;
        this.queryEmbeddingCache = queryEmbeddingCache;
        this.chapterChunkCache = chapterChunkCache;
    }

    public List<RetrievedChunk> chapterWindow(Long bookId, int spineIndex, int start, int end) {
        Long userId = currentUserId();
        requireOwnedBook(userId, bookId);
        requireReadyIndex(userId, bookId);
        return chunkMapper.chapterWindow(userId, bookId, spineIndex, start, end).stream()
                .map(this::toRetrievedChunk).toList();
    }

    public List<RetrievedChunk> reviewChapter(Long bookId, int spineIndex, Integer maxChunkIndex) {
        Long userId = currentUserId();
        requireOwnedBook(userId, bookId);
        requireReadyIndex(userId, bookId);
        return chunkMapper.sampleChapter(userId, bookId, spineIndex, maxChunkIndex, 6).stream()
                .map(this::toRetrievedChunk)
                .toList();
    }

    /**
     * Returns the full chapter when it fits within {@code maxChars} (leveraging strong long-context
     * models without losing middle passages), otherwise falls back to even chapter sampling.
     */
    public List<RetrievedChunk> retrieveChapterForLongContext(
            Long bookId, int spineIndex, Integer maxChunkIndex, int maxChars) {
        Long userId = currentUserId();
        requireOwnedBook(userId, bookId);
        requireReadyIndex(userId, bookId);
        List<BookChunk> full = chapterChunkCache != null
                ? chapterChunkCache.getChapterChunks(userId, bookId, spineIndex, maxChunkIndex,
                        () -> chunkMapper.findChapterChunks(userId, bookId, spineIndex, null))
                : chunkMapper.findChapterChunks(userId, bookId, spineIndex, maxChunkIndex);
        int totalChars = full.stream().mapToInt(c -> c.getContent() == null ? 0 : c.getContent().length()).sum();
        if (totalChars <= maxChars) {
            return full.stream().map(this::toRetrievedChunk).toList();
        }
        return chunkMapper.sampleChapter(userId, bookId, spineIndex, maxChunkIndex, 6).stream()
                .map(this::toRetrievedChunk)
                .toList();
    }

    /**
     * Spoiler-safe first-mention lookup for character names, places, or terms: returns earliest and
     * most recent narrative occurrences strictly at or before {@code maxChunkIndex} in reading order.
     */
    public List<RetrievedChunk> findFirstMentions(
            Long bookId, String term, Integer maxChunkIndex, int earliestLimit, int recentLimit) {
        Long userId = currentUserId();
        if (term == null || term.isBlank()) {
            throw new BusinessException("Entity term must not be blank");
        }
        int boundedEarliest = Math.max(1, Math.min(earliestLimit, 5));
        int boundedRecent = Math.max(0, Math.min(recentLimit, 5));
        requireOwnedBook(userId, bookId);
        requireReadyIndex(userId, bookId);
        String trimmedTerm = term.trim();
        List<BookChunk> matches = chapterChunkCache != null
                ? chapterChunkCache.getFirstMentions(userId, bookId, trimmedTerm, maxChunkIndex,
                        boundedEarliest, boundedRecent,
                        () -> chunkMapper.findFirstMentions(
                                userId, bookId, trimmedTerm, maxChunkIndex, boundedEarliest, boundedRecent))
                : chunkMapper.findFirstMentions(
                        userId, bookId, trimmedTerm, maxChunkIndex, boundedEarliest, boundedRecent);
        return matches.stream()
                .map(this::toRetrievedChunk)
                .toList();
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }

    /**
     * Expands up to limit matches by one adjacent chunk in the same spine item.
     * maxChunkIndex is an inclusive reading boundary; null permits the whole book.
     */
    public List<RetrievedChunk> retrieve(Long bookId, String query, int limit, Integer maxChunkIndex) {
        return retrieve(bookId, query, limit, maxChunkIndex, UnaryOperator.identity());
    }

    public List<RetrievedChunk> retrieve(Long bookId, String query, int limit, Integer maxChunkIndex,
                                          UnaryOperator<RetrievedChunk> visible) {
        Long userId = currentUserId();
        if (query == null || query.isBlank()) {
            throw new BusinessException("Query must not be blank");
        }
        if (limit < 1 || limit > MAX_MATCHES) {
            throw new BusinessException("Retrieval limit must be between 1 and 20");
        }
        requireOwnedBook(userId, bookId);
        ParseJob readyJob = requireReadyIndex(userId, bookId);
        String normalizedQuery = query.trim();
        boolean usePgroonga = lexicalCapability.isPgroongaAvailable();
        if (ChunkIndexWriter.LEXICAL_ONLY_MODEL.equals(readyJob.getEmbeddingModel())) {
            List<BookChunk> rawChunks = retrieveLexicalChunks(
                    userId, bookId, normalizedQuery, limit, maxChunkIndex, usePgroonga);
            return rankVisible(normalizedQuery, rawChunks, visible);
        }

        EmbeddingClient modelClient = embeddingClient
                .orElseThrow(() -> new BusinessException(503, "Embedding model is not configured"));
        String model = modelClient.modelName();
        if (!model.equals(readyJob.getEmbeddingModel())) {
            throw new BusinessException(409, "Book index uses a different embedding model");
        }
        if (modelClient.dimensions() != VECTOR_DIMENSIONS) {
            throw new IllegalStateException("Embedding dimensions must match vector(1536)");
        }

        String vectorJson;
        var needs = multiStage && multiQuery && limit>=2 && usePgroonga
                ? EvidencePlan.parse(normalizedQuery).needs() : List.<String>of();
        if (independentNeeds && !needs.isEmpty()) {
            warmQueries(bookId,java.util.stream.Stream.concat(java.util.stream.Stream.of(normalizedQuery),needs.stream()).toList());
        }
        try {
            vectorJson = embedQueryVectorJson(modelClient, normalizedQuery);
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            log.warn("In-book query embedding failed for book {}, falling back to lexical search: {}",
                    bookId, exception.getClass().getSimpleName());
            List<BookChunk> lexicalChunks = retrieveLexicalChunks(
                    userId, bookId, normalizedQuery, limit, maxChunkIndex, usePgroonga);
            return rankVisible(normalizedQuery, lexicalChunks, visible);
        }
        String pgroongaQuery = usePgroonga ? lexicalCapability.hybridPassageQuery(normalizedQuery) : "";
        if (multiStage && !pgroongaQuery.isEmpty()) {
            int pool = Math.min(MAX_MATCHES, limit * 4);
            var candidates = direct(userId, bookId, normalizedQuery, vectorJson, model, pool, maxChunkIndex, visible);
            if (candidates.isEmpty()) return List.of();
            var ordered = PassageRanker.order(normalizedQuery, candidates);
            if (multiQuery && limit >= 2) {
                var groups = new java.util.ArrayList<List<RetrievedChunk>>();
                for (var need : needs) {
                    String vector=vectorJson;
                    if (independentNeeds) {
                        try { vector=embedQueryVectorJson(modelClient,need); }
                        catch (RuntimeException unavailable) { continue; }
                    }
                    var hits = direct(userId, bookId, need, vector, model, pool, maxChunkIndex, visible);
                    groups.add(rank(need, PassageRanker.order(need, hits), limit));
                }
                if (!groups.isEmpty()) {
                    return PassageRanker.merge(rank(normalizedQuery, ordered, limit), groups, limit);
                }
            }
            return rank(normalizedQuery, ordered, limit);
        }
        List<BookChunk> rawChunks = usePgroonga && !pgroongaQuery.isEmpty()
                ? chunkMapper.retrievePgroonga(
                        userId, bookId, normalizedQuery, pgroongaQuery, vectorJson, model, limit, maxChunkIndex)
                : chunkMapper.retrieve(
                        userId, bookId, normalizedQuery, vectorJson, model, limit, maxChunkIndex);
        return rankVisible(normalizedQuery, rawChunks, visible);
    }

    private List<RetrievedChunk> direct(long user, long book, String query, String vector, String model, int pool,
                                         Integer max, UnaryOperator<RetrievedChunk> visible) {
        String terms = PgroongaQuerySanitizer.expandedPassageQuery(query);
        if (terms.isBlank()) return List.of();
        return chunkMapper.retrievePgroonga(user, book, query, terms, vector, model, pool, max).stream()
                .filter(c -> c.getDirectRank() != null)
                .sorted(java.util.Comparator.comparingInt(BookChunk::getDirectRank))
                .map(this::toRetrievedChunk).map(visible).filter(java.util.Objects::nonNull).toList();
    }

    private List<RetrievedChunk> rank(String query, List<RetrievedChunk> ordered, int limit) {
        if (ordered.isEmpty()) return List.of();
        if (childWindows) return PassageRanker.rankWindows(query, ordered, limit, reranker);
        return reranker.rerank(query, ordered, Math.min(limit, ordered.size())).stream().limit(limit).toList();
    }

    /** Expand only after ranking. Each sibling keeps its own citation identity and visibility mask. */
    public List<RetrievedChunk> withParent(List<RetrievedChunk> direct, Integer upper,
                                           UnaryOperator<RetrievedChunk> visible) {
        if (!parentContext || direct.isEmpty()) return direct;
        var seed=direct.getFirst();
        var anchor=seed.anchor();
        if (anchor==null || !"BODY".equals(seed.sectionRole())) return direct;
        var layout=anchor.layout();
        int index=anchor.chunkIndex();
        int start=layout==null ? Math.max(0,index-1) : layout.parentStart();
        int end=layout==null ? index+1 : layout.parentEnd();
        if (start<0 || start>index || end<index || end-start>2) return direct;
        if (upper!=null) end=Math.min(upper,end);
        var result=new java.util.LinkedHashMap<Long,RetrievedChunk>();
        direct.forEach(hit -> result.put(hit.chunkId(),hit));
        for (var sibling : chapterWindow(seed.bookId(),anchor.spineIndex(),start,end)) {
            var a=sibling.anchor();
            if (a==null || !java.util.Objects.equals(a.chapterTitle(),anchor.chapterTitle())
                    || layout!=null && (a.layout()==null || a.layout().section()!=layout.section())) continue;
            var clipped=visible.apply(sibling);
            if (clipped!=null) result.putIfAbsent(clipped.chunkId(),clipped);
        }
        return List.copyOf(result.values());
    }

    private List<RetrievedChunk> rankVisible(String normalizedQuery, List<BookChunk> rawChunks,
                                             UnaryOperator<RetrievedChunk> visible) {
        List<RetrievedChunk> candidates = rawChunks.stream().map(this::toRetrievedChunk)
                .map(visible).filter(java.util.Objects::nonNull).toList();
        if (candidates.isEmpty()) return List.of();
        return reranker.rerank(normalizedQuery, candidates, candidates.size());
    }

    private List<BookChunk> retrieveLexicalChunks(
            Long userId, Long bookId, String normalizedQuery, int limit,
            Integer maxChunkIndex, boolean usePgroonga) {
        if (usePgroonga) {
            String pgroongaQuery = lexicalCapability.lexicalPassageQuery(normalizedQuery);
            if (!pgroongaQuery.isEmpty()) {
                List<BookChunk> hits = chunkMapper.retrievePgroongaLexical(
                        userId, bookId, normalizedQuery, pgroongaQuery, limit, maxChunkIndex);
                if (!hits.isEmpty()) {
                    return hits;
                }
            }
        }
        return chunkMapper.retrieveLexical(userId, bookId, normalizedQuery, limit, maxChunkIndex);
    }

    private void requireOwnedBook(Long userId, Long bookId) {
        long count = bookMapper.selectCount(Wrappers.<Book>lambdaQuery()
                .eq(Book::getId, bookId)
                .eq(Book::getUserId, userId));
        if (count == 0) {
            throw new BusinessException(404, "\u4e66\u7c4d\u4e0d\u5b58\u5728");
        }
    }

    private ParseJob requireReadyIndex(Long userId, Long bookId) {
        ParseJob job = jobMapper.selectOne(Wrappers.<ParseJob>lambdaQuery()
                .eq(ParseJob::getUserId, userId)
                .eq(ParseJob::getBookId, bookId));
        if (job == null || !ParseJobStatus.READY.name().equals(job.getStatus())) {
            throw new BusinessException(409, "Book index is not ready");
        }
        return job;
    }

    private String embedQueryVectorJson(EmbeddingClient modelClient, String normalizedQuery) {
        if (queryEmbeddingCache != null) {
            return queryEmbeddingCache.embedQueryVectorJson(modelClient, normalizedQuery);
        }
        List<float[]> vectors = modelClient.embed(List.of(EmbeddingClient.queryText(modelClient, normalizedQuery)));
        if (vectors.size() != 1 || vectors.getFirst().length != VECTOR_DIMENSIONS) {
            throw new IllegalStateException("Expected one 1536-dimensional query embedding");
        }
        float[] vector = vectors.getFirst();
        boolean nonzero = false;
        for (float value : vector) {
            if (!Float.isFinite(value)) {
                throw new IllegalStateException("Query embedding must contain only finite values");
            }
            nonzero |= value != 0;
        }
        if (!nonzero) {
            throw new IllegalStateException("Query embedding must be nonzero for cosine retrieval");
        }
        return toJson(vector);
    }

    private String toJson(float[] vector) {
        try {
            return objectMapper.writeValueAsString(vector);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize query embedding", exception);
        }
    }

    private RetrievedChunk toRetrievedChunk(BookChunk chunk) {
        try {
            SourceAnchor anchor = objectMapper.readValue(chunk.getAnchorJson(), SourceAnchor.class);
            return new RetrievedChunk(chunk.getId(), chunk.getBookId(), chunk.getContent(), anchor, chunk.getSectionRole());
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to read source anchor", exception);
        }
    }
}
