package com.readingagent.modules.cache;

import com.readingagent.modules.pipeline.chunk.entity.BookChunk;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReadingCacheUnitTest {

    @Test
    void queryEmbeddingCacheDeduplicatesNormalizedQueriesAndSeparatesModels() {
        QueryEmbeddingCache cache = new QueryEmbeddingCache(100, 10);
        EmbeddingClient clientA = mock(EmbeddingClient.class);
        when(clientA.modelName()).thenReturn("bge-m3");
        when(clientA.queryInstruction()).thenReturn("");
        when(clientA.embed(anyList())).thenReturn(List.of(unitVector(1f, 0f)));

        EmbeddingClient clientB = mock(EmbeddingClient.class);
        when(clientB.modelName()).thenReturn("text-embedding-3-small");
        when(clientB.queryInstruction()).thenReturn("");
        when(clientB.embed(anyList())).thenReturn(List.of(unitVector(0f, 1f)));

        String first = cache.embedQueryVectorJson(clientA, "  Meursault   Trial ");
        String second = cache.embedQueryVectorJson(clientA, "meursault trial");
        String otherModel = cache.embedQueryVectorJson(clientB, "meursault trial");

        assertThat(second).isEqualTo(first);
        assertThat(otherModel).isNotEqualTo(first);
        verify(clientA, times(1)).embed(List.of("Meursault   Trial"));
        verify(clientB, times(1)).embed(List.of("meursault trial"));
        assertThat(cache.stats().hitCount()).isEqualTo(1L);
    }

    @Test
    void queryEmbeddingCacheRejectsInvalidVectorsAndDegradesSafely() {
        QueryEmbeddingCache cache = new QueryEmbeddingCache(100, 10);
        EmbeddingClient badClient = mock(EmbeddingClient.class);
        when(badClient.modelName()).thenReturn("broken");
        when(badClient.queryInstruction()).thenReturn("");
        when(badClient.embed(anyList())).thenReturn(List.of(new float[1536])); // zero vector

        assertThatThrownBy(() -> cache.embedQueryVectorJson(badClient, "test"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(cache.embedQueryVectorJsonSafe(Optional.of(badClient), "test")).isEmpty();
        assertThat(cache.embedQueryVectorJsonSafe(Optional.empty(), "test")).isEmpty();
    }

    @Test
    void chapterChunkCacheReusesFullSpineAcrossBoundariesAndEvictsPerBook() {
        ChapterChunkCache cache = new ChapterChunkCache(100, 10, 100, 10);
        AtomicInteger loads = new AtomicInteger();

        List<BookChunk> upToOne = cache.getChapterChunks(1L, 10L, 2, 1, () -> {
            loads.incrementAndGet();
            return List.of(chunk(0, "c0"), chunk(1, "c1"), chunk(2, "c2"));
        });
        List<BookChunk> upToTwo = cache.getChapterChunks(1L, 10L, 2, 2, () -> {
            loads.incrementAndGet();
            return List.of();
        });
        var rows = cache.getSpinePositionRows(1L, 10L, 2, () -> {
            loads.incrementAndGet();
            return List.of();
        });

        assertThat(upToOne).extracting(BookChunk::getChunkIndex).containsExactly(0, 1);
        assertThat(upToTwo).extracting(BookChunk::getChunkIndex).containsExactly(0, 1, 2);
        assertThat(rows).hasSize(3);
        assertThat(loads.get()).isEqualTo(1);

        // Another book's entry should survive evicting book 10
        cache.getChapterChunks(1L, 20L, 1, null, () -> List.of(chunk(0, "other")));
        cache.evictBook(1L, 10L);

        cache.getChapterChunks(1L, 10L, 2, null, () -> {
            loads.incrementAndGet();
            return List.of(chunk(0, "reloaded"));
        });
        assertThat(loads.get()).isEqualTo(2);

        AtomicInteger otherLoads = new AtomicInteger();
        var stillCached = cache.getChapterChunks(1L, 20L, 1, null, () -> {
            otherLoads.incrementAndGet();
            return List.of();
        });
        assertThat(stillCached).hasSize(1);
        assertThat(otherLoads.get()).isZero();
    }

    @Test
    void graphVersionCacheInvalidatesOnlyBumpedUser() {
        GraphVersionCache cache = new GraphVersionCache(100, 10);
        AtomicInteger user1Loads = new AtomicInteger();
        AtomicInteger user2Loads = new AtomicInteger();

        assertThat(cache.getOrLoad(1L, "ns", "overview", () -> "u1-v" + user1Loads.incrementAndGet()))
                .isEqualTo("u1-v1");
        assertThat(cache.getOrLoad(1L, "ns", "overview", () -> "u1-v" + user1Loads.incrementAndGet()))
                .isEqualTo("u1-v1");
        assertThat(cache.getOrLoad(2L, "ns", "overview", () -> "u2-v" + user2Loads.incrementAndGet()))
                .isEqualTo("u2-v1");

        cache.bump(1L);

        assertThat(cache.getOrLoad(1L, "ns", "overview", () -> "u1-v" + user1Loads.incrementAndGet()))
                .isEqualTo("u1-v2");
        assertThat(cache.getOrLoad(2L, "ns", "overview", () -> "u2-v" + user2Loads.incrementAndGet()))
                .isEqualTo("u2-v1");
        assertThat(user1Loads.get()).isEqualTo(2);
        assertThat(user2Loads.get()).isEqualTo(1);
    }

    private static BookChunk chunk(int index, String content) {
        BookChunk c = new BookChunk();
        c.setId((long) (index + 1));
        c.setChunkIndex(index);
        c.setContent(content);
        return c;
    }

    private static float[] unitVector(float first, float second) {
        float[] v = new float[1536];
        v[0] = first;
        v[1] = second;
        return v;
    }
}
