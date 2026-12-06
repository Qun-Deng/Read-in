package com.readingagent.modules.rag.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.book.mapper.BookMapper;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.pipeline.job.entity.ParseJob;
import com.readingagent.modules.pipeline.job.mapper.ParseJobMapper;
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
}
