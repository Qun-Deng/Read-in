package com.readingagent.modules.readingagent.engine;

import com.readingagent.modules.readingagent.context.EvidenceRegistry;
import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;

class GuardedReadingTest {
    @Test void editionSpecificInterpretationCannotUseOpenEndedSynthesis() {
        var question = new ReadingAgentRequest(null,UUID.randomUUID(),"脚注如何解释这个词？",null,null);
        assertThat(GuardedReading.plan(book, question)).isEqualTo(GuardedReading.FACT);
        var conditional = new ClaimEvidence("","停止",ClaimEvidence.Kind.GUESS);
        assertThat(conditional.supports("如果断电会怎样？","如果断电则停止。",false)).isTrue();
        assertThat(conditional.supports("设备停止了吗？","如果断电则停止。",false)).isFalse();
        assertThat(ClaimEvidence.LEGACY.supports("这个比喻有什么局限？","不是甲而是乙。",false)).isFalse();
    }

    @Test void checksEventModalityAndSourceBoundFields() {
        var registry = new EvidenceRegistry();
        registry.registerPassage(7L,3L,"海港","一","张先生猜测是小林。张先生介绍了小林。张先生提到了小林。",1,3,"BODY");
        String pick = """
                {"status":"SUPPORTED","items":[{"id":"C1:S2","subject":"张先生","event":"介绍","kind":"FACT","answer":"小林"}]}
                """;
        String q = "张先生介绍了谁？";
        var visible = registry.allEvidence();
        assertThat(FactAnswer.verify(pick,visible,q).text()).contains("小林");
        for (String bad : List.of(pick.replace("张先生","李女士"),pick.replace("介绍","确认"),
                pick.replace("S2","S3").replace("介绍","提到"),pick.replace("S2","S1").replace("介绍","猜测"))) {
            assertThat(FactAnswer.verify(bad,visible,q).status()).isEqualTo(FactAnswer.Status.INSUFFICIENT);
        }
        assertThat(FactAnswer.verify(pick.replace("S2","S1").replace("介绍","猜测"),visible,"确实是谁？")
                .status()).isEqualTo(FactAnswer.Status.INSUFFICIENT);
    }

    private final ResolvedScope book = new ResolvedScope(1L, ScopeLevel.READ_SO_FAR, 3L, "海港", 2, true, 8,
            null, null, ZoneOffset.UTC, UUID.randomUUID());

    @Test
    void doesNotUseAnUnattributedGuessAsALaterStatement() {
        var registry = new EvidenceRegistry();
        registry.registerPassage(7L,3L,"海港","一","应该是北门。过桥后，我告诉大家要去南门。",1,3,"BODY");
        String question = "过桥后，他告诉大家要去哪里？";
        String pick = """
                {"status":"SUPPORTED","items":[{"id":"C1:S1"}]}
                """;
        assertThat(FactAnswer.verify(pick, registry.allEvidence(), question).reason())
                .isEqualTo(FactAnswer.Reason.UNSUPPORTED_CLAIM);
        assertThat(FactAnswer.verify(pick.replace("S1","S2"), registry.allEvidence(), question).text())
                .contains("南门").doesNotContain("北门");
    }

    @Test
    void keepsBothNamesAsUntrustedSearchHintsForFollowUps() {
        var history = List.of(new HistoryMessage("USER", "阿宁是谁？"), new HistoryMessage("ASSISTANT", "是张宁。"));
        var follow = FollowUpQuery.resolve(book, "她去了哪里？", history);
        assertThat(follow.names()).containsExactly("张宁","阿宁");
        assertThat(follow.query()).contains("张宁", "阿宁", "去了哪里");
    }

    @Test
    void sentenceIdsAreBoundToVisiblePassagesAndUntrustedClaimsAreNotEmitted() {
        var registry = new EvidenceRegistry();
        registry.registerPassage(7L,3L,"海港","一","雾散了。管理员在东门。",1,3,"BODY");
        var result = FactAnswer.verify("""
                {"status":"SUPPORTED","items":[{"id":"C1:S2","answer":"西门"},{"id":"C1:S3","answer":"未来"}]}
                """,registry.allEvidence());
        assertThat(result.reason()).isEqualTo(FactAnswer.Reason.UNKNOWN_ID);
        assertThat(result.status()).isEqualTo(FactAnswer.Status.PARTIAL);
        assertThat(result.text()).contains("管理员在东门。","[C1]").doesNotContain("西门","未来","雾散");
        assertThat(FactAnswer.verify("{broken",registry.allEvidence()).reason()).isEqualTo(FactAnswer.Reason.INVALID_OUTPUT);
    }

    @Test
    void resolvesAnExplicitSubjectBeforeSearchAndAsksWhenTwoArePlausible() {
        var prior = new HistoryMessage("USER", "谁负责登记？");
        var single = List.of(prior, new HistoryMessage("ASSISTANT", "是林舟。[C1]"));
        var query = FollowUpQuery.resolve(book, "他去了哪里？", single);
        assertThat(query.query()).isEqualTo("林舟 去了哪里？");
        assertThat(FollowUpQuery.resolve(book, "他到底是谁？", List.of()).clarify()).isTrue();
        var two = List.of(prior, new HistoryMessage("ASSISTANT", "林舟和小满。"));
        assertThat(FollowUpQuery.resolve(book, "他是谁？", two).clarify()).isTrue();
        assertThat(FollowUpQuery.resolve(book, "后者去了哪里？", two).subject()).isEqualTo("小满");
        var action = new ReadingAgentRequest(null, book.requestId(), "他回顾众人时说了什么？", null, null);
        assertThat(GuardedReading.plan(book, action)).isEqualTo(GuardedReading.FACT);
    }

    @Test
    void resolvesStructuredAnswersWithoutTrustingInventedDetailsOrInlineCitationLabels() {
        var registry = new EvidenceRegistry();
        registry.registerPassage(7L, 3L, "海港", "一", "站长[13]住在东街。\n他在等车。", 1, 3, "BODY");
        String item = """
                {"label":"C1","quote":"站长住在东街。","answer":"东街"}
                """;
        var full = FactAnswer.verify("{\"status\":\"SUPPORTED\",\"items\":[" + item + "]}",registry.allEvidence());
        assertThat(full.status()).isEqualTo(FactAnswer.Status.SUPPORTED);
        assertThat(full.text()).startsWith("东街").contains("[C1]").doesNotContain("[13]");
        var partial = FactAnswer.verify("""
                {"status":"SUPPORTED","items":[{"label":"C1","quote":"站长[13]住在东街。","answer":"南街"},
                 {"label":"C3","quote":"他明天回来。"}]}
                """,registry.allEvidence());
        assertThat(partial.status()).isEqualTo(FactAnswer.Status.PARTIAL);
        assertThat(partial.text()).contains("东街", "其余部分").doesNotContain("南街","明天");
        assertThat(FactAnswer.verify("{\"status\":\"AMBIGUOUS\"}", registry.allEvidence()).status())
                .isEqualTo(FactAnswer.Status.AMBIGUOUS);
        assertThat(FactAnswer.verify("站长[C99]住在东街。[C1]", registry.allEvidence()).status())
                .isEqualTo(FactAnswer.Status.INSUFFICIENT);
    }

    @Test
    void resolvesOnlyUniqueAnchorsAndRendersTheActualSentenceRatherThanModelText() {
        var registry = new EvidenceRegistry();
        registry.registerPassage(9L, 3L, "海港", "一", "天亮了。原来[17]他并不是船长。船长尚未抵达。", 1, 3, "BODY");
        var result = FactAnswer.verify("""
                {"status":"SUPPORTED","items":[{"label":"[C1]","anchor":"原来他并不是船长","answer":"船长"}]}
                """, registry.allEvidence());
        assertThat(result.text()).startsWith("“原来他并不是船长。”").doesNotContain("尚未", "[17]");
        registry.registerPassage(10L, 3L, "海港", "一", "城郊(12)有座旧仓库。", 1, 5, "BODY");
        var gloss = FactAnswer.verify("""
                {"status":"SUPPORTED","items":[{"label":"C2","anchor":"城郊有座旧仓库","answer":"新仓库"}]}
                """, registry.allEvidence());
        assertThat(gloss.text()).contains("城郊(12)有座旧仓库").doesNotContain("新仓库");
        assertThat(FactAnswer.verify("""
                {"status":"SUPPORTED","items":[{"label":"C1","anchor":"船长","answer":"他是船长"}]}
                """, registry.allEvidence()).status()).isEqualTo(FactAnswer.Status.INSUFFICIENT);
    }

    @Test
    void backgroundPermissionAndHintsDoNotAuthorizeAnEnding() {
        var scope = new ResolvedScope(1L, ScopeLevel.READ_SO_FAR, 3L, "海港", 2, true, 8,
                null, null, ZoneOffset.UTC, UUID.randomUUID(), true);
        for (String hint : List.of("DRAFT_REFLECTION", "EXPLAIN_SELECTION", "SELECTION_QA")) {
            var request = new ReadingAgentRequest(null, scope.requestId(), "结合历史背景暗示最终结局", hint, null);
            assertThat(GuardedReading.plan(scope, request)).isEqualTo(GuardedReading.FACT);
        }
    }

    @Test
    void rejectsUnsupportedClaimsAndCitationSwapsIncludingAcrossChunkBoundaries() {
        var registry = new EvidenceRegistry();
        registry.registerPassage(8L, 3L, "海港", "一", "晨雾笼罩港口。", 1, 3, "BODY");
        registry.registerPassage(9L, 3L, "海港", "一", "渔船驶出海湾。", 1, 4, "BODY");
        for (String invalid : List.of("晨雾笼罩港口。[C2]", "渔船驶出海湾。[C9]", "据说港口随后消失。[C1]",
                "晨雾笼罩港口。[C1]她再也没有回来", "UNKNOWN")) {
            var stream = Flux.just(invalid.substring(0, 2), invalid.substring(2));
            assertThat(GuardedReading.verified(stream, registry.allEvidence()).collectList().block())
                    .containsExactly(GuardedReading.INSUFFICIENT);
        }
        var safe = GuardedReading.verified(Flux.just("“渔船驶出海湾。” [C", "2]。\nUNKNOWN"), registry.allEvidence());
        assertThat(safe.blockFirst()).contains("渔船驶出海湾。", "[C2]", "其余部分");
        assertThat(GuardedReading.verified(Flux.empty(), registry.allEvidence()).collectList().block()).isEmpty();
    }
}
