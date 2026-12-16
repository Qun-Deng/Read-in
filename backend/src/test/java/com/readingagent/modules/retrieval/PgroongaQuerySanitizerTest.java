package com.readingagent.modules.retrieval;

import com.readingagent.modules.retrieval.service.PgroongaQuerySanitizer;
import com.readingagent.modules.retrieval.service.LexicalSearchCapability;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PgroongaQuerySanitizerTest {
    @Test
    void lexicalAndHybridExperimentsDoNotEnableEachOther() {
        var lexical = new LexicalSearchCapability(null, true);
        var hybrid = new LexicalSearchCapability(null, false, true);
        String q = "哪本书里写到夜间图书馆？";
        assertThat(lexical.hybridPassageQuery(q)).isEqualTo(PgroongaQuerySanitizer.toQuery(q));
        assertThat(hybrid.lexicalPassageQuery(q)).isEqualTo(PgroongaQuerySanitizer.toQuery(q));
        assertThat(hybrid.hybridPassageQuery(q)).isEqualTo(lexical.lexicalPassageQuery(q)).contains(" OR 夜间");
    }

    @Test
    void expandsLongQuestionsOnlyWithBoundedDistinctHanPairs() {
        String query = PgroongaQuerySanitizer.expandedPassageQuery("哪本书里写到夜间图书馆？");
        assertThat(query.split(" OR ")).contains("哪本书里写到夜间图书馆", "夜间", "图书", "书馆")
                .doesNotContain("哪本", "本书", "书里").doesNotHaveDuplicates();
        assertThat(PgroongaQuerySanitizer.expandedPassageQuery("火车站 诗集")).isEqualTo("火车站 OR 诗集");
        assertThat(PgroongaQuerySanitizer.expandedPassageQuery("alpha +beta -OR")).isEqualTo("alpha OR beta");
        assertThat(PgroongaQuerySanitizer.expandedPassageQuery("一二三四五六七八九十春夏秋冬日月星辰").split(" OR "))
                .hasSize(12);
    }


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
