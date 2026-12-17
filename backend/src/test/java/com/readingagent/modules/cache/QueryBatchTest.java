package com.readingagent.modules.cache;

import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class QueryBatchTest {
    @Test void concurrentSingleAndBatchShareOneCallAndNeverCacheFailure() throws Exception {
        var cache=new QueryEmbeddingCache();
        var model=mock(EmbeddingClient.class);
        var vector=new float[1536];
        vector[1]=1;
        var gate=new java.util.concurrent.CountDownLatch(1);
        when(model.embed(anyList())).thenThrow(new IllegalStateException("unavailable")).thenAnswer(inv->{
            assertThat(gate.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            return List.of(vector);
        });
        assertThatThrownBy(()->cache.embedQueryVectorJson(model,"one")).isInstanceOf(IllegalStateException.class);
        try(var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var calls=java.util.stream.IntStream.range(0,32).mapToObj(i->pool.submit(()->i%2==0
                    ? cache.embedQueryVectorJson(model," one ")
                    : cache.embedQueries(model,List.of("ONE","one")).getLast())).toList();
            gate.countDown();
            var expected=calls.getFirst().get(6,java.util.concurrent.TimeUnit.SECONDS);
            for(var c:calls) assertThat(c.get(6,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(expected);
        }
        verify(model,times(2)).embed(anyList());
    }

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
