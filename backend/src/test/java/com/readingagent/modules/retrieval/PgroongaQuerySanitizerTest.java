package com.readingagent.modules.retrieval;

import com.readingagent.modules.retrieval.service.PgroongaQuerySanitizer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PgroongaQuerySanitizerTest {

    @Test
    void preservesSingleCjkPhraseAndStripsPunctuation() {
        assertThat(PgroongaQuerySanitizer.toQuery("萨拉玛诺每天几点出门遛狗？"))
                .isEqualTo("萨拉玛诺每天几点出门遛狗");
    }

    @Test
    void joinsMultipleTermsWithOrAndRemovesGroongaOperators() {
        assertThat(PgroongaQuerySanitizer.toQuery("\"feedback\" (loops) -ignored +systems"))
                .isEqualTo("feedback OR loops OR ignored OR systems");
    }

    @Test
    void deduplicatesTermsAndDropsBooleanKeywords() {
        assertThat(PgroongaQuerySanitizer.toQuery("alpha OR beta AND alpha"))
                .isEqualTo("alpha OR beta");
    }

    @Test
    void returnsEmptyForBlankOrPurePunctuation() {
        assertThat(PgroongaQuerySanitizer.toQuery("   ")).isEmpty();
        assertThat(PgroongaQuerySanitizer.toQuery("()\"\"?!。，")).isEmpty();
    }
}
