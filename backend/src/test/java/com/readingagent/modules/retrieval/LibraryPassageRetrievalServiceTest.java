package com.readingagent.modules.retrieval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.CrossBookChunkRow;
import com.readingagent.modules.cache.QueryEmbeddingCache;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.pipeline.embedding.EmbeddingCooldownException;
import com.readingagent.modules.retrieval.service.LexicalSearchCapability;
import com.readingagent.modules.retrieval.service.LibraryPassageRetrievalService;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LibraryPassageRetrievalServiceTest {
    private final BookChunkMapper chunkMapper = mock(BookChunkMapper.class);
    private final EmbeddingClient embeddingClient = mock(EmbeddingClient.class);

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Test
    void usesPgroongaHybridQueryWhenPgroongaIsAvailable() {
        UserContext.setUserId(5L);
        var service = new LibraryPassageRetrievalService(
                chunkMapper, Optional.of(embeddingClient), new ObjectMapper(), LexicalSearchCapability.fixed(true));
        when(embeddingClient.modelName()).thenReturn("bge-m3");
        when(embeddingClient.embed(anyList())).thenReturn(List.of(vector(1f)));
        when(chunkMapper.retrieveCrossBookPgroonga(
                eq(5L), isNull(), eq("萨拉玛诺 遛狗"), eq("萨拉玛诺 OR 遛狗"), anyString(), eq("bge-m3"), eq(5)))
                .thenReturn(List.of(new CrossBookChunkRow(
                        12L, 3L, "局外人", "上午十一时，傍晚六时，老头都要牵狗散步。",
                        "{\"spineIndex\":3,\"chapterTitle\":\"第三章\",\"chunkIndex\":14,\"excerpt\":\"上午十一时\"}")));

        var matches = service.search("萨拉玛诺 遛狗", null, 5);

        assertThat(matches).hasSize(1);
        assertThat(matches.getFirst().bookTitle()).isEqualTo("局外人");
        assertThat(matches.getFirst().chunkIndex()).isEqualTo(14);
        verify(chunkMapper).retrieveCrossBookPgroonga(
                eq(5L), isNull(), eq("萨拉玛诺 遛狗"), eq("萨拉玛诺 OR 遛狗"), anyString(), eq("bge-m3"), eq(5));
    }

    @Test
    void degradesToPgroongaLexicalSearchWhenEmbeddingFails() {
        UserContext.setUserId(5L);
        var service = new LibraryPassageRetrievalService(
                chunkMapper, Optional.of(embeddingClient), new ObjectMapper(), LexicalSearchCapability.fixed(true));
        when(embeddingClient.embed(anyList())).thenThrow(new EmbeddingCooldownException());
        when(chunkMapper.retrieveCrossBookPgroongaLexical(5L, 9L, "阿尔吉侬？", "阿尔吉侬", 4))
                .thenReturn(List.of(new CrossBookChunkRow(
                        88L, 12L, "献给阿尔吉侬的花束", "阿尔吉侬是一只白鼠。",
                        "{\"spineIndex\":1,\"chapterTitle\":\"进步报告1\",\"chunkIndex\":2,\"excerpt\":\"阿尔吉侬\"}")));

        var matches = service.search("阿尔吉侬？", 9L, 4);

        assertThat(matches).hasSize(1);
        assertThat(matches.getFirst().chunkId()).isEqualTo(88L);
    }

    @Test
    void cacheDoesNotTurnBudgetPermissionOrVectorErrorsIntoLexicalSearch() {
        UserContext.setUserId(5L);
        var service = new LibraryPassageRetrievalService(chunkMapper, Optional.of(embeddingClient),
                new ObjectMapper(), LexicalSearchCapability.fixed(false), Optional.of(new QueryEmbeddingCache()));
        var budget = new BusinessException(429, "over budget");
        var denied = new BusinessException(403, "forbidden");
        when(embeddingClient.embed(anyList())).thenThrow(budget).thenThrow(denied)
                .thenReturn(List.of(vector(Float.NaN)));

        assertThatThrownBy(() -> service.search("query", 9L, 4)).isSameAs(budget);
        assertThatThrownBy(() -> service.search("query", 9L, 4)).isSameAs(denied);
        assertThatThrownBy(() -> service.search("query", 9L, 4)).isInstanceOf(IllegalStateException.class);
        verify(chunkMapper, never()).retrieveCrossBookLexical(5L, 9L, "query", 4);
    }

    @Test
    void rejectsUnauthorizedCalls() {
        var service = new LibraryPassageRetrievalService(
                chunkMapper, Optional.of(embeddingClient), new ObjectMapper(), LexicalSearchCapability.fixed(false));

        assertThatThrownBy(() -> service.search("query", null, 5))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(401));
    }

    private static float[] vector(float first) {
        float[] v = new float[1536];
        v[0] = first;
        return v;
    }
}
