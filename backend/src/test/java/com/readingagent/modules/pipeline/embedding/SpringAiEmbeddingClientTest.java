package com.readingagent.modules.pipeline.embedding;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SpringAiEmbeddingClientTest {
    private final EmbeddingModel model = mock(EmbeddingModel.class);

    @Test
    void zeroPadsSmallerModelsWithoutChangingCosineSimilarity() {
        when(model.embed(List.of("a", "b"))).thenReturn(List.of(new float[]{3, 4}, new float[]{4, 3}));
        var client = new SpringAiEmbeddingClient(model, "small", 6, "", true);

        List<float[]> vectors = client.embed(List.of("a", "b"));

        assertThat(vectors.get(0)).containsExactly(3, 4, 0, 0, 0, 0);
        assertThat(cosine(vectors.get(0), vectors.get(1))).isEqualTo(24f / 25f);
    }

    @Test
    void leavesVectorsAloneWithoutZeroPadding() {
        when(model.embed(List.of("a"))).thenReturn(List.of(new float[]{3, 4}));

        assertThat(new SpringAiEmbeddingClient(model, "small", 6, "", false).embed(List.of("a")).getFirst())
                .hasSize(2);
    }

    @Test
    void prefixesOnlyQueriesWithTheInstruction() {
        var client = new SpringAiEmbeddingClient(model, "bge", 6, "为这个句子生成表示以用于检索相关文章：", false);

        assertThat(EmbeddingClient.queryText(client, "狗")).isEqualTo("为这个句子生成表示以用于检索相关文章：狗");
        assertThat(EmbeddingClient.queryText(new SpringAiEmbeddingClient(model, "m", 6, "", false), "狗"))
                .isEqualTo("狗");
    }

    private static float cosine(float[] a, float[] b) {
        float dot = 0;
        float na = 0;
        float nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return (float) (dot / Math.sqrt(na * nb));
    }
}
