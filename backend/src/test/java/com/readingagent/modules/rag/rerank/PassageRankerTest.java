package com.readingagent.modules.rag.rerank;

import com.readingagent.modules.rag.model.RetrievedChunk;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class PassageRankerTest {
    @Test
    void promotesDistinctTopicMatchesAndDoesNotRewardKeywordRepetition() {
        var first = new RetrievedChunk(1L,5L,"港口".repeat(30),null,"BODY");
        var second = new RetrievedChunk(2L,5L,"港口到了，灯塔旁响起了汽笛。",null,"BODY");
        var hits = List.of(first,second);
        assertThat(PassageRanker.order("港口 灯塔 汽笛",hits)).containsExactly(second,first);
        assertThat(PassageRanker.order("港口",hits)).containsExactly(first,second);
        assertThat(PassageRanker.order("为什么",hits)).containsExactly(first,second);
    }
}
