package com.readingagent.modules.retrieval;

import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper.SpineChunkPositionRow;
import com.readingagent.modules.reading.mapper.ReadingProgressMapper;
import com.readingagent.modules.reading.model.entity.ReadingProgress;
import com.readingagent.modules.retrieval.model.ReadingPositionQuery;
import com.readingagent.modules.retrieval.service.ReadingPositionResolver;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ReadingPositionResolverTest {
    private final BookChunkMapper chunkMapper = mock(BookChunkMapper.class);
    private final ReadingProgressMapper progressMapper = mock(ReadingProgressMapper.class);
    private final ReadingPositionResolver resolver = new ReadingPositionResolver(chunkMapper, progressMapper);

    @Test
    void guidedRecallUsesAnAnchorAndOnlyLetsClientBoundsNarrowIt() {
        when(chunkMapper.findSpineChunksForPosition(1L, 10L, 2)).thenReturn(List.of(
                new SpineChunkPositionRow(5, "当前可见的第一段"),
                new SpineChunkPositionRow(6, "同章后文")));
        when(chunkMapper.findMaxChunkIndexUpToSpine(1L, 10L, 1)).thenReturn(4);

        assertThat(resolver.resolveGuarded(1L,
                new ReadingPositionQuery(10L, 100, 2, "当前可见", 1.0, true)))
                .isEqualTo(new ReadingPositionResolver.GuardedPosition(2, 5, 4));
        assertThat(resolver.resolveGuarded(1L,
                new ReadingPositionQuery(10L, 3, 2, "当前可见", 1.0, true)).chunk()).isEqualTo(3);
        assertThat(resolver.resolveGuarded(1L,
                new ReadingPositionQuery(10L, 100, 2, "无法匹配", 1.0, true)).chunk()).isEqualTo(4);
        assertThat(resolver.resolveGuarded(1L,
                new ReadingPositionQuery(10L, 100, 1, null, 1.0, true)).chunk()).isNull();
    }

    @Test
    void guardedReadingUsesEarliestMatchAndRawOffsetRatherThanTheNormalizedLength() {
        when(chunkMapper.findSpineChunksForPosition(1L, 10L, 1)).thenReturn(List.of(
                new SpineChunkPositionRow(0, "前文 当前\n可见未读"),
                new SpineChunkPositionRow(1, "后文当前可见")));
        assertThat(resolver.resolveGuarded(1L, ReadingPositionQuery.of(10L, 1, "当前可见", 1.0, true)))
                .isEqualTo(new ReadingPositionResolver.GuardedPosition(1, 0, "前文 当前\n可见".length()));
    }

    @Test
    void returnsNullWhenSpoilerGuardDisabled() {
        Integer result = resolver.resolveMaxChunkIndex(1L, ReadingPositionQuery.unbounded(10L));

        assertThat(result).isNull();
        verifyNoInteractions(chunkMapper, progressMapper);
    }

    @Test
    void honorsExplicitMaxChunkIndexWhenProvided() {
        var query = new ReadingPositionQuery(10L, 42, 3, "ignored", 0.5, true);

        assertThat(resolver.resolveMaxChunkIndex(1L, query)).isEqualTo(42);
        verifyNoInteractions(chunkMapper, progressMapper);
    }

    @Test
    void matchesExactAnchorExcerptWithinSpine() {
        when(chunkMapper.findSpineChunksForPosition(1L, 10L, 3)).thenReturn(List.of(
                new SpineChunkPositionRow(10, "萨拉玛诺住在楼梯尽头，养着一只患皮肤病的老猎犬。"),
                new SpineChunkPositionRow(11, "上午十一时，傍晚六时，老头都要牵狗散步。"),
                new SpineChunkPositionRow(12, "后续章节里的剧透段落。")));

        Integer resolved = resolver.resolveMaxChunkIndex(1L,
                ReadingPositionQuery.of(10L, 3, "上午十一时， 傍晚六时", 0.9, true));

        assertThat(resolved).isEqualTo(11);
    }

    @Test
    void matchesAnchorExcerptCrossingChunkBoundaryUsingTailProbe() {
        when(chunkMapper.findSpineChunksForPosition(1L, 10L, 3)).thenReturn(List.of(
                new SpineChunkPositionRow(10, "前一段结尾的句子是阿尔吉侬在迷宫里跑得非常快而且几乎从不犯错"),
                new SpineChunkPositionRow(11, "紧接着第二段开头说查理看着白鼠心里既羡慕又害怕以后的实验结果")));

        String crossBoundary = "在迷宫里跑得非常快而且几乎从不犯错紧接着第二段开头说查理看着白鼠心里既羡慕又害怕以后的实验结果";
        Integer resolved = resolver.resolveMaxChunkIndex(1L,
                ReadingPositionQuery.of(10L, 3, crossBoundary, null, true));

        assertThat(resolved).isEqualTo(11);
    }

    @Test
    void fallsBackToChapterFractionWhenAnchorNotMatched() {
        when(chunkMapper.findSpineChunksForPosition(1L, 10L, 2)).thenReturn(List.of(
                new SpineChunkPositionRow(5, "A".repeat(100)),
                new SpineChunkPositionRow(6, "B".repeat(100)),
                new SpineChunkPositionRow(7, "C".repeat(100)),
                new SpineChunkPositionRow(8, "D".repeat(100))));

        assertThat(resolver.resolveMaxChunkIndex(1L, ReadingPositionQuery.of(10L, 2, null, 0.0, true)))
                .isEqualTo(5);
        assertThat(resolver.resolveMaxChunkIndex(1L, ReadingPositionQuery.of(10L, 2, null, 0.45, true)))
                .isEqualTo(6);
        assertThat(resolver.resolveMaxChunkIndex(1L, ReadingPositionQuery.of(10L, 2, null, 1.0, true)))
                .isEqualTo(8);
    }

    @Test
    void fallsBackToSavedReadingProgressSpineAndSpineEnd() {
        ReadingProgress saved = new ReadingProgress();
        saved.setSpineIndex(4);
        when(progressMapper.selectOwned(1L, 10L)).thenReturn(saved);
        when(chunkMapper.findSpineChunksForPosition(1L, 10L, 4)).thenReturn(List.of(
                new SpineChunkPositionRow(20, "Ch4 part 1"),
                new SpineChunkPositionRow(21, "Ch4 part 2")));

        Integer resolved = resolver.resolveMaxChunkIndex(1L,
                ReadingPositionQuery.of(10L, null, null, null, true));

        assertThat(resolved).isEqualTo(21);
    }

    @Test
    void fallsBackToHighestPriorSpineChunkWhenCurrentSpineHasNoTextChunks() {
        when(chunkMapper.findSpineChunksForPosition(1L, 10L, 5)).thenReturn(List.of());
        when(chunkMapper.findMaxChunkIndexUpToSpine(1L, 10L, 5)).thenReturn(19);

        Integer resolved = resolver.resolveMaxChunkIndex(1L,
                ReadingPositionQuery.of(10L, 5, null, null, true));

        assertThat(resolved).isEqualTo(19);
    }
}
