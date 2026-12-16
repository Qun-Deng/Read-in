package com.readingagent.modules.cache;

import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class QueryBatchTest {
    @Test void distinctQueriesHaveDistinctEmbeddingsWithOneBatch() {
        var cache=new QueryEmbeddingCache();
        var model=mock(EmbeddingClient.class);
        var first=new float[1536];
        var second=new float[1536];
        first[1]=1;
        second[2]=1;
        when(model.embed(anyList())).thenReturn(List.of(first,second));
        var rows=cache.embedQueries(model,List.of("南门","北港","南门"));
        assertThat(rows.get(0)).isEqualTo(rows.get(2)).isNotEqualTo(rows.get(1));
        assertThat(cache.embedQueryVectorJson(model,"北港")).isEqualTo(rows.get(1));
        verify(model).embed(anyList());
    }
}
