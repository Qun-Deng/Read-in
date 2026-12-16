package com.readingagent.modules.readingagent.context;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class EvidenceSentenceTest {
    @Test
    void offsetsReproduceTheClippedSourceWithoutSplittingSurrogatePairs() {
        var registry = new EvidenceRegistry();
        String source = "长".repeat(239) + "\uD840\uDC00这是一段原文。”\n只读到这里";
        var entry = registry.registerPassage(7L,2L,"书","章",source,1,2,"BODY");
        var parts = EvidenceSentence.split(entry.item());
        assertThat(parts).extracting(EvidenceSentence::id).containsExactly("C1:S1","C1:S2","C1:S3");
        for (var part : parts) {
            assertThat(part.text()).isEqualTo(source.substring(part.start(),part.end()));
            assertThat(Character.isLowSurrogate(part.text().charAt(0))).isFalse();
            assertThat(Character.isHighSurrogate(part.text().charAt(part.text().length()-1))).isFalse();
        }
    }
}
