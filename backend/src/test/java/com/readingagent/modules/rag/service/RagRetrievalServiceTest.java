package com.readingagent.modules.rag.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.book.mapper.BookMapper;
import com.readingagent.modules.cache.QueryEmbeddingCache;
import com.readingagent.modules.pipeline.chunk.entity.BookChunk;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.pipeline.embedding.EmbeddingCooldownException;
import com.readingagent.modules.pipeline.indexing.ChunkIndexWriter;
import com.readingagent.modules.pipeline.job.entity.ParseJob;
import com.readingagent.modules.pipeline.job.mapper.ParseJobMapper;
import com.readingagent.modules.rag.model.RetrievedChunk;
import com.readingagent.modules.rag.rerank.ChunkReranker;
import com.readingagent.modules.rag.rerank.NoOpChunkReranker;
import com.readingagent.modules.retrieval.service.LexicalSearchCapability;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RagRetrievalServiceTest {
    private BookMapper bookMapper;
    private ParseJobMapper jobMapper;
    private BookChunkMapper chunkMapper;
    private EmbeddingClient embeddingClient;
    private RagRetrievalService service;

    @BeforeEach
    void setUp() {
        bookMapper = mock(BookMapper.class);
        jobMapper = mock(ParseJobMapper.class);
        chunkMapper = mock(BookChunkMapper.class);
        embeddingClient = mock(EmbeddingClient.class);
        service = new RagRetrievalService(bookMapper, jobMapper, chunkMapper,
                Optional.of(embeddingClient), new ObjectMapper());
        UserContext.setUserId(20L);
        when(bookMapper.selectCount(any())).thenReturn(1L);
        ParseJob job = new ParseJob();
        job.setStatus("READY");
        job.setEmbeddingModel("test-model");
        when(jobMapper.selectOne(any())).thenReturn(job);
        when(embeddingClient.modelName()).thenReturn("test-model");
        when(embeddingClient.dimensions()).thenReturn(1536);
    }

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void rejectsBlankQueriesBeforeReadingOrEmbedding(String query) {
        assertThatThrownBy(() -> service.retrieve(10L, query, 1, null))
                .isInstanceOf(BusinessException.class).hasMessage("Query must not be blank");
        verifyNoInteractions(bookMapper, jobMapper, chunkMapper, embeddingClient);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 21})
    void boundsTheNumberOfMatches(int limit) {
        assertThatThrownBy(() -> service.retrieve(10L, "query", limit, null))
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(bookMapper, jobMapper, chunkMapper, embeddingClient);
    }

    @Test
    void rejectsConfiguredDimensionMismatchWithoutCallingTheProvider() {
        when(embeddingClient.dimensions()).thenReturn(768);
        assertThatThrownBy(() -> service.retrieve(10L, "query", 1, null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("vector(1536)");
        verify(embeddingClient, never()).embed(anyList());
        verifyNoInteractions(chunkMapper);
    }

    @Test
    void returnsServiceUnavailableWhenTheEmbeddingModelIsNotConfigured() {
        service = new RagRetrievalService(bookMapper, jobMapper, chunkMapper,
                Optional.empty(), new ObjectMapper());
        assertThatThrownBy(() -> service.retrieve(10L, "query", 1, null))
                .isInstanceOfSatisfying(BusinessException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(503));
    }

    @ParameterizedTest
    @MethodSource("invalidEmbeddings")
    void rejectsInvalidProviderVectorsBeforeSql(List<float[]> vectors) {
        when(embeddingClient.embed(anyList())).thenReturn(vectors);
        assertThatThrownBy(() -> service.retrieve(10L, "query", 1, null))
                .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(chunkMapper);
    }

    static Stream<List<float[]>> invalidEmbeddings() {
        float[] nan = new float[1536];
        nan[0] = Float.NaN;
        float[] infinity = new float[1536];
        infinity[0] = Float.POSITIVE_INFINITY;
        return Stream.of(List.<float[]>of(), List.of(new float[1536], new float[1536]),
                List.of(new float[768]), List.of(new float[1536]), List.of(nan), List.of(infinity));
    }

    @Test
    void propagatesProviderFailureWithoutFallingBackToUnrelatedData() {
        RuntimeException failure = new IllegalStateException("Embedding provider unavailable");
        when(embeddingClient.embed(anyList())).thenThrow(failure);
        assertThatThrownBy(() -> service.retrieve(10L, "query", 1, null)).isSameAs(failure);
        verifyNoInteractions(chunkMapper);
    }

    @Test
    void cooldownKeepsReaderBoundaryAndVisibilityMask() {
        when(embeddingClient.embed(anyList())).thenThrow(new EmbeddingCooldownException());
        when(chunkMapper.retrieveLexical(20L, 10L, "query", 2, 5))
                .thenReturn(List.of(bookChunk(1L, 3, "visible"), bookChunk(2L, 5, "redacted")));
        var results = service.retrieve(10L, "query", 2, 5, hit -> hit.chunkId() == 2L ? null : hit);
        assertThat(results).extracting(RetrievedChunk::chunkId).containsExactly(1L);
        verify(chunkMapper).retrieveLexical(20L, 10L, "query", 2, 5);
    }

    @Test
    void transientProviderFailureAllowsScopedLexicalSearch() {
        when(embeddingClient.embed(anyList())).thenThrow(new TransientAiException("HTTP 503"));
        service.retrieve(10L, "query", 2, 5);
        verify(chunkMapper).retrieveLexical(20L, 10L, "query", 2, 5);
    }

    @ParameterizedTest
    @MethodSource("hardFailures")
    void hardFailuresPropagateFromBothBatchAndSingleLookup(RuntimeException failure) {
        when(embeddingClient.embed(anyList())).thenThrow(failure);
        assertThatThrownBy(() -> service.retrieve(10L, "query", 2, 5)).isSameAs(failure);
        enableIndependentQueries();
        assertThatThrownBy(() -> service.retrieve(10L, "第一处原文？第二处原文", 2, 5)).isSameAs(failure);
        verifyNoInteractions(chunkMapper);
    }

    @Test
    void failedBatchFallsBackWithoutIssuingASecondRequest() {
        enableIndependentQueries();
        String question = "第一处原文？第二处原文";
        when(embeddingClient.embed(anyList())).thenThrow(new TransientAiException("HTTP 503"));
        service.retrieve(10L, question, 2, 5);
        verify(embeddingClient).embed(List.of(question, "第一处原文", "第二处原文"));
        verify(embeddingClient).embed(anyList());
        verify(chunkMapper).retrievePgroongaLexical(eq(20L), eq(10L), eq(question), anyString(), eq(2), eq(5));
    }

    private void enableIndependentQueries() {
        service = new RagRetrievalService(bookMapper, jobMapper, chunkMapper,
                Optional.of(embeddingClient), new ObjectMapper(), new NoOpChunkReranker(),
                Optional.of(LexicalSearchCapability.fixed(true)), Optional.of(new QueryEmbeddingCache()), Optional.empty());
        ReflectionTestUtils.setField(service, "multiStage", true);
        ReflectionTestUtils.setField(service, "multiQuery", true);
        ReflectionTestUtils.setField(service, "independentNeeds", true);
    }

    static Stream<RuntimeException> hardFailures() {
        return Stream.of(new BusinessException(401, "unauthorized"), new BusinessException(403, "forbidden"),
                new BusinessException(404, "book not found"), new BusinessException(429, "budget exceeded"),
                new NonTransientAiException("HTTP 403 - model_not_found"), new IllegalArgumentException("position"),
                new TransientAiException("wrapped", new BusinessException(403, "tenant")),
                new TransientAiException("wrapped", new InterruptedException()),
                new RuntimeException("unexpected"), new java.util.concurrent.CancellationException());
    }

    @Test
    void usesTheIdentityCapturedBeforeEmbedding() {
        float[] vector = new float[1536];
        vector[0] = 1;
        when(embeddingClient.embed(anyList())).thenAnswer(invocation -> {
            UserContext.clear();
            return List.of(vector);
        });
        assertThat(service.retrieve(10L, "query", 1, null)).isEmpty();
        verify(chunkMapper).retrieve(eq(20L), eq(10L), eq("query"), anyString(),
                eq("test-model"), eq(1), isNull());
    }

    @Test
    void delegatesRetrievedCandidatesToConfiguredReranker() {
        ChunkReranker reranker = (query, candidates, topK) -> candidates.reversed();
        service = new RagRetrievalService(bookMapper, jobMapper, chunkMapper,
                Optional.of(embeddingClient), new ObjectMapper(), reranker);
        float[] vector = new float[1536];
        vector[0] = 1;
        when(embeddingClient.embed(anyList())).thenReturn(List.of(vector));
        when(chunkMapper.retrieve(eq(20L), eq(10L), eq("query"), anyString(), eq("test-model"), eq(2), isNull()))
                .thenReturn(List.of(bookChunk(1L, 0, "first"), bookChunk(2L, 1, "second")));

        List<RetrievedChunk> result = service.retrieve(10L, "query", 2, null);

        assertThat(result).extracting(RetrievedChunk::chunkId).containsExactly(2L, 1L);
    }

    @Test
    void returnsFullChapterForLongContextWhenWithinCharLimit() {
        when(chunkMapper.findChapterChunks(20L, 10L, 2, null))
                .thenReturn(List.of(bookChunk(1L, 0, "short one"), bookChunk(2L, 1, "short two")));

        List<RetrievedChunk> result = service.retrieveChapterForLongContext(10L, 2, null, 100);

        assertThat(result).extracting(RetrievedChunk::chunkId).containsExactly(1L, 2L);
        verify(chunkMapper, never()).sampleChapter(20L, 10L, 2, null, 6);
    }

    @Test
    void fallsBackToSamplingWhenChapterExceedsLongContextCharLimit() {
        when(chunkMapper.findChapterChunks(20L, 10L, 2, null))
                .thenReturn(List.of(bookChunk(1L, 0, "a".repeat(80)), bookChunk(2L, 1, "b".repeat(80))));
        when(chunkMapper.sampleChapter(20L, 10L, 2, null, 6))
                .thenReturn(List.of(bookChunk(1L, 0, "a".repeat(80))));

        List<RetrievedChunk> result = service.retrieveChapterForLongContext(10L, 2, null, 100);

        assertThat(result).extracting(RetrievedChunk::chunkId).containsExactly(1L);
        verify(chunkMapper).sampleChapter(20L, 10L, 2, null, 6);
    }

    @Test
    void retrievesLexicallyWithoutEmbeddingClientWhenBookIsLexicalOnly() {
        ParseJob lexicalJob = new ParseJob();
        lexicalJob.setStatus("READY");
        lexicalJob.setEmbeddingModel(ChunkIndexWriter.LEXICAL_ONLY_MODEL);
        when(jobMapper.selectOne(any())).thenReturn(lexicalJob);
        when(chunkMapper.retrieveLexical(20L, 10L, "默尔索", 5, 12))
                .thenReturn(List.of(bookChunk(1L, 3, "默尔索走回房间")));
        service = new RagRetrievalService(bookMapper, jobMapper, chunkMapper,
                Optional.empty(), new ObjectMapper());

        List<RetrievedChunk> result = service.retrieve(10L, "默尔索", 5, 12);

        assertThat(result).extracting(RetrievedChunk::chunkId).containsExactly(1L);
        verify(chunkMapper).retrieveLexical(20L, 10L, "默尔索", 5, 12);
    }

    @Test
    void fallsBackToLexicalRetrievalWhenEmbeddingCallFailsWithProviderError() {
        when(embeddingClient.embed(anyList())).thenThrow(new RuntimeException("HTTP 404 Not Found"));
        when(chunkMapper.retrieveLexical(20L, 10L, "太阳", 3, null))
                .thenReturn(List.of(bookChunk(4L, 1, "烈日炙烤着海滩")));

        List<RetrievedChunk> result = service.retrieve(10L, "太阳", 3, null);

        assertThat(result).extracting(RetrievedChunk::chunkId).containsExactly(4L);
        verify(chunkMapper).retrieveLexical(20L, 10L, "太阳", 3, null);
    }

    private BookChunk bookChunk(Long id, int index, String content) {
        BookChunk chunk = new BookChunk();
        chunk.setId(id);
        chunk.setBookId(10L);
        chunk.setChunkIndex(index);
        chunk.setContent(content);
        chunk.setAnchorJson("{\"chapterTitle\":\"Chapter\",\"spineIndex\":2,\"chunkIndex\":"
                + index + ",\"excerpt\":\"ex\"}");
        return chunk;
    }
}
