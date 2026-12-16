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
                new ReadingPositionQuery(10L, 100, 2, "当前可见")))
                .isEqualTo(new ReadingPositionResolver.GuardedPosition(2, 5, 4));
        assertThat(resolver.resolveGuarded(1L,
                new ReadingPositionQuery(10L, 3, 2, "当前可见")).chunk()).isEqualTo(3);
        assertThat(resolver.resolveGuarded(1L,
                new ReadingPositionQuery(10L, 100, 2, "无法匹配")).chunk()).isEqualTo(4);
        assertThat(resolver.resolveGuarded(1L,
                new ReadingPositionQuery(10L, 100, 1, null)).chunk()).isNull();
    }

    @Test
    void guardedReadingUsesEarliestMatchAndRawOffsetRatherThanTheNormalizedLength() {
        when(chunkMapper.findSpineChunksForPosition(1L, 10L, 1)).thenReturn(List.of(
                new SpineChunkPositionRow(0, "前文 当前\n可见未读"),
                new SpineChunkPositionRow(1, "后文当前可见")));
        assertThat(resolver.resolveGuarded(1L, new ReadingPositionQuery(10L, null, 1, "当前可见")))
                .isEqualTo(new ReadingPositionResolver.GuardedPosition(1, 0, "前文 当前\n可见".length()));
    }

    @Test
    void resolvesRepeatedTailByLongerAnchorButNeverExceedsTheCap() {
        String repeated = "相同的页尾文字".repeat(4);
        when(chunkMapper.findSpineChunksForPosition(1L, 10L, 2)).thenReturn(List.of(
                new SpineChunkPositionRow(5, "甲" + repeated), new SpineChunkPositionRow(6, "乙" + repeated + "未读")));
        assertThat(resolver.resolveGuarded(1L, new ReadingPositionQuery(10L, null, 2, "乙" + repeated)))
                .isEqualTo(new ReadingPositionResolver.GuardedPosition(2, 6, repeated.length() + 1));
        assertThat(resolver.resolveGuarded(1L, new ReadingPositionQuery(10L, 5, 2, "乙" + repeated)).chunk())
                .isEqualTo(5);
    }

    @Test
    void unknownPositionOrClientCapAloneCannotAuthorizeText() {
        assertThat(resolver.resolveGuarded(1L, new ReadingPositionQuery(10L, 42, null, null)).chunk()).isNull();
        verifyNoInteractions(chunkMapper);
    }

    @Test
    void savedSpineWithoutAnchorOnlyPermitsCompletedChapters() {
        ReadingProgress saved = new ReadingProgress();
        saved.setSpineIndex(4);
        when(progressMapper.selectOwned(1L, 10L)).thenReturn(saved);
        when(chunkMapper.findMaxChunkIndexUpToSpine(1L, 10L, 3)).thenReturn(19);
        assertThat(resolver.resolveGuarded(1L, new ReadingPositionQuery(10L, null, null, null)))
                .isEqualTo(new ReadingPositionResolver.GuardedPosition(4, 19, null));
    }

    @Test
    void matchesEndOfVisibleTextAcrossTwoChunks() {
        when(chunkMapper.findSpineChunksForPosition(1L, 10L, 3)).thenReturn(List.of(
                new SpineChunkPositionRow(10, "上一段的尾部"),
                new SpineChunkPositionRow(11, "紧接着第二段开头说查理看着白鼠心里既羡慕又害怕以后的实验结果。未读")));
        var position = resolver.resolveGuarded(1L, new ReadingPositionQuery(10L, null, 3,
                "上一段的尾部紧接着第二段开头说查理看着白鼠心里既羡慕又害怕以后的实验结果。"));
        assertThat(position.chunk()).isEqualTo(11);
        assertThat(position.visibleChars()).isEqualTo("紧接着第二段开头说查理看着白鼠心里既羡慕又害怕以后的实验结果。".length());
    }
}
