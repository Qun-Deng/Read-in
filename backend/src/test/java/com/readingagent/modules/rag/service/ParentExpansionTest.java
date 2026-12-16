package com.readingagent.modules.rag.service;

import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.model.RetrievedChunk;
import com.readingagent.modules.readingagent.context.SpoilerBoundary;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ParentExpansionTest {
    private RetrievedChunk hit(int index,int section) {
        var layout=new SourceAnchor.Layout("chapter.xhtml",section,3,0,6,3,5);
        var anchor=new SourceAnchor("同名章节",1,index,"可见不可见",layout);
        return new RetrievedChunk((long)index,11L,"可见不可见",anchor,"BODY");
    }

    @Test void expansionClipsCurrentPageAndRejectsUnrelatedSections() {
        var rag=mock(RagRetrievalService.class,CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(rag,"parentContext",true);
        var scope=new ResolvedScope(2L,ScopeLevel.READ_SO_FAR,11L,"书名",1,true,4,
                null,null,ZoneOffset.UTC,UUID.randomUUID(),false,null,2,null);
        var first=hit(3,5);
        doReturn(List.of(first,hit(4,5),hit(5,5))).when(rag).chapterWindow(11L,1,3,4);
        var expanded=rag.withParent(List.of(first),4,c->SpoilerBoundary.visiblePassage(scope,c));
        assertThat(expanded).extracting(RetrievedChunk::chunkId).containsExactly(3L,4L);
        assertThat(expanded.getLast().content()).isEqualTo("可见");
        doReturn(List.of(hit(4,7))).when(rag).chapterWindow(11L,1,3,4);
        assertThat(rag.withParent(List.of(first),4,c->c)).containsExactly(first);
    }
}
