package com.readingagent.modules.graph;

import static org.assertj.core.api.Assertions.assertThat;

import com.readingagent.modules.graph.concept.ConceptNormalizer;
import org.junit.jupiter.api.Test;

class ConceptNormalizerTest {
    @Test
    void cleansDisplayNamesAndBuildsMatchingKeys() {
        assertThat(ConceptNormalizer.displayName("  「自由 意志」。 ")).contains("自由 意志");
        assertThat(ConceptNormalizer.displayName("Ｅｎｔｒｏｐｙ")).contains("Entropy");
        assertThat(ConceptNormalizer.key("自由 意志")).isEqualTo(ConceptNormalizer.key("自由意志"));
        assertThat(ConceptNormalizer.key("Free-Will")).isEqualTo("freewill");
    }

    @Test
    void rejectsEmptyAndOverlongNames() {
        assertThat(ConceptNormalizer.displayName("  ，。 ")).isEmpty();
        assertThat(ConceptNormalizer.displayName(null)).isEmpty();
        assertThat(ConceptNormalizer.displayName("长".repeat(33))).isEmpty();
        assertThat(ConceptNormalizer.displayName("长".repeat(32))).isPresent();
    }
}
