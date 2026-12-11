package com.readingagent.modules.echo;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.CrossBookChunkRow;
import com.readingagent.modules.echo.tool.CrossBookChunkSearchInput;
import com.readingagent.modules.echo.tool.CrossBookChunkSearchTool;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CrossBookChunkSearchToolTest {
    private final BookChunkMapper chunkMapper = mock(BookChunkMapper.class);
    private final EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
    private final CrossBookChunkSearchTool tool = new CrossBookChunkSearchTool(
            chunkMapper, Optional.of(embeddingClient), new ObjectMapper());
    private final CrossBookChunkSearchInput input =
            new CrossBookChunkSearchInput("feedback loops", 11L, 6);

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Test
    void returnsEmptyWhenNoOtherBookChunkMatches() {
        UserContext.setUserId(7L);
        when(embeddingClient.embed(anyList())).thenReturn(List.of(vector(1)));
        when(embeddingClient.modelName()).thenReturn("test-model");

        assertThat(tool.execute(input)).isEmpty();
    }

    @Test
    void rejectsMalformedEmbeddingOutput() {
        UserContext.setUserId(7L);
        when(embeddingClient.embed(anyList())).thenReturn(List.of(new float[3]));

        assertThatThrownBy(() -> tool.execute(input))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("1536-dimensional");
    }

    @Test
    void requiresAnEmbeddingClient() {
        UserContext.setUserId(7L);
        CrossBookChunkSearchTool unavailable =
                new CrossBookChunkSearchTool(chunkMapper, Optional.empty(), new ObjectMapper());

        assertThatThrownBy(() -> unavailable.execute(input))
                .isInstanceOfSatisfying(BusinessException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(503));
    }

    @Test
    void fallsBackToLexicalSearchWhenEmbeddingProviderFails() {
        UserContext.setUserId(7L);
        when(embeddingClient.embed(anyList())).thenThrow(new RuntimeException("HTTP 404 Not Found"));
        when(chunkMapper.retrieveCrossBookLexical(7L, 11L, "feedback loops", 6)).thenReturn(List.of(
                new CrossBookChunkRow(
                        99L,
                        22L,
                        "Thinking in Systems",
                        "Feedback loops stabilize systems.",
                        "{\"spineIndex\":1,\"chapterTitle\":\"Ch1\",\"chunkIndex\":0,\"excerpt\":\"Feedback loops\"}")));

        var results = tool.execute(input);

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().chunkId()).isEqualTo(99L);
        assertThat(results.getFirst().bookTitle()).isEqualTo("Thinking in Systems");
    }

    private float[] vector(float first) {
        float[] vector = new float[1536];
        vector[0] = first;
        return vector;
    }
}
