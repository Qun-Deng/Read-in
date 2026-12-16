package com.readingagent.modules.memory.repository;

import com.readingagent.modules.memory.model.MemoryType;
import com.readingagent.modules.memory.model.ReaderMemoryVO;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class PreferenceRecallTest {
    @Test void simpleQuestionsOnlyAndNeverResolveConflictsByRecency() {
        assertThat(PreferenceRecall.explicitQuestion("我喜欢怎么整理人物关系？")).isTrue();
        for (String q : List.of("人物关系是什么？","按我偏好帮我分析人物关系？","我希望修改人物偏好？","我之前的批注提过人物吗？")) {
            assertThat(PreferenceRecall.explicitQuestion(q)).isFalse();
        }
        var first = preference(1,7,false);
        var other = new ReaderMemoryVO(2L,MemoryType.PREFERENCE_HINT,"不要给提示",null,null,null,null,null);
        assertThat(PreferenceRecall.HINT.current(List.of(preference(3,7,true),first,first,other)))
                .containsExactly(first,other);
    }
    @Test
    void bookTitlesAndAdjacentTopicsCannotSuppressTheRequestedPreference() {
        var clue = new ReaderMemoryVO(1L,MemoryType.PREFERENCE_HINT,"按案件归类线索",null,null,null,null,null);
        var hint = new ReaderMemoryVO(2L,MemoryType.PREFERENCE_HINT,"《生活探案》每次给一条提示",null,null,null,null,null);
        String q = "我在探案时如何整理？";
        assertThat(PreferenceRecall.topic(q).merge(q,null,List.of(hint,clue),List.of(hint),2)).containsExactly(clue,hint);
        assertThat(PreferenceRecall.topic("我想怎么梳理人物关系？")).isNotEqualTo(PreferenceRecall.topic("我喜欢如何介绍人物？"));
    }

    @Test
    void prioritizesInScopeActivePreferencesAndReplacesConflictingSemanticHits() {
        String question = "我希望怎么提示？";
        var slot = PreferenceRecall.topic(question);
        var newest = preference(3,7,false);
        var disabled = preference(4,7,true);
        var other = preference(5,8,false);
        var previous = preference(2,7,false);
        assertThat(slot.merge(question,7L,List.of(other,disabled,newest,previous),List.of(previous),3))
                .containsExactly(newest);
        assertThat(PreferenceRecall.topic("请概括本章")).isNull();
    }

    private ReaderMemoryVO preference(long id,long book,boolean disabled) {
        return new ReaderMemoryVO(id, MemoryType.PREFERENCE_HINT, "分段给提示", null, List.of(book),
                null, null, null, disabled);
    }
}
