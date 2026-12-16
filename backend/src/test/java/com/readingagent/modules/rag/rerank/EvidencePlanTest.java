package com.readingagent.modules.rag.rerank;

import com.readingagent.modules.rag.model.RetrievedChunk;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class EvidencePlanTest {
    @Test void separatesOnlyExplicitNeedsAndReservesCoverage() {
        var plan = EvidencePlan.parse("分别定位上山的缘由与下山的经过。");
        assertThat(plan.needs()).containsExactly("上山的缘由", "下山的经过。");
        assertThat(EvidencePlan.parse("张三和李四是什么关系？").needs()).isEmpty();
        assertThat(EvidencePlan.parse("去哪里了？只引用已经确认的材料。").needs()).isEmpty();
        assertThat(EvidencePlan.parse("他从哪里来？他要去哪里？").needs()).hasSize(2);
        assertThat(plan.reserve(List.of("上山甲","上山乙","下山丙"), (q,s) -> s.startsWith(q.substring(0,2)) ? 1 : 0))
                .containsExactly("上山甲","下山丙","上山乙");
    }

    @Test void childrenKeepParentAndNeverCountTwice() {
        var first = new RetrievedChunk(1L, 7L, "甲".repeat(500)+"山顶", null);
        var other = new RetrievedChunk(2L, 7L, "下山", null);
        assertThat(PassageRanker.rankWindows("山顶",List.of(first,other),2,new NoOpChunkReranker()))
                .containsExactly(first, other);
        assertThat(PassageRanker.merge(List.of(first,other), List.of(List.of(other),List.of(other)), 2))
                .containsExactly(other,first);
    }
}
