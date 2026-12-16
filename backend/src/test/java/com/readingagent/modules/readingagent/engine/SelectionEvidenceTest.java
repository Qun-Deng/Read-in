package com.readingagent.modules.readingagent.engine;

import com.readingagent.modules.readingagent.engine.SelectionEvidence.Slice;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class SelectionEvidenceTest {
    @Test
    void findsInteriorAndOverlappingSelectionsWithoutJoiningUnrelatedChunks() {
        var a = new Slice(7, "章", 3, "山中有一段古道");
        var b = new Slice(8, "章", 4, "古道旁开满鲜花");
        assertThat(SelectionEvidence.locate(List.of(b,a), "一段古道旁", null)).containsExactly(b,a);
        assertThat(SelectionEvidence.locate(List.of(b,a), "开 满", null)).containsExactly(b);
        assertThat(SelectionEvidence.locate(List.of(new Slice(9, "下一章", 5, "走来"), b), "鲜花走来", null)).isEmpty();
    }
}
