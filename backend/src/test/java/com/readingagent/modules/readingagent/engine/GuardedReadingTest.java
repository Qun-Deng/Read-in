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
    }

    private final ResolvedScope book = new ResolvedScope(1L, ScopeLevel.READ_SO_FAR, 3L, "海港", 2, true, 8,
            null, null, ZoneOffset.UTC, UUID.randomUUID());

    @Test void historyIsPairedBoundedAndNotLimitedToShortAnswers() {
        var longAnswer = new HistoryMessage("ASSISTANT", "港口管理员是小张。" + "背景资料。".repeat(20));
        var question = new HistoryMessage("USER", "谁在港口？");
        assertThat(QueryUnderstanding.recent(List.of(question, longAnswer))).containsExactly(question, longAnswer);
        assertThat(QueryUnderstanding.recent(List.of(longAnswer))).isEmpty();
        assertThat(QueryUnderstanding.recent(List.of(question, longAnswer, question))).isEmpty();
    }

    @Test void referentsAreBoundToVisibleHistoryAndNotOldNames() {
        String raw = """
            {"standalone":"张宁去了哪里？","subjects":["张宁","阿宁"],"anchor":"阿宁",
            "relation":"AFTER","needs":[{"aspect":"去向","query":"张宁 去向"}]}
            """;
        var history = List.of(new HistoryMessage("USER","阿宁是谁？"), new HistoryMessage("ASSISTANT","是张宁。"));
        assertThat(QueryUnderstanding.parse("她去了哪里？", history, raw).subjects()).containsExactly("张宁","阿宁");
        var unbound = QueryUnderstanding.parse("她去了哪里？", List.of(), raw);
        assertThat(unbound.subjects()).isEmpty();
        assertThat(unbound.anchor()).isEmpty();
        var ambiguous = QueryUnderstanding.parse("他是谁？", history, "{\"relation\":\"AMBIGUOUS\"}");
        assertThat(ambiguous.needs().getFirst().query()).isEqualTo("他是谁？");
        assertThat(ambiguous.subjects()).isEmpty();
    }

    @Test void optionalMetadataDoesNotInvalidateAUsableRewrite() {
        var frame = QueryUnderstanding.parse("他家后来怎么办？",
                List.of(new HistoryMessage("USER", "谁被困？"), new HistoryMessage("ASSISTANT", "林舟。")), """
                {"standalone":"林舟的家人后来怎么办？","subjects":["林舟","林舟的家人",null],
                "anchor":"被困以后","relation":"AFTER","affected":"林舟的家人",
                "needs":[{"aspect":"后续处置","query":"林舟 家庭 处置","alternate":null}]}
                """);
        assertThat(frame.subjects()).containsExactly("林舟");
        assertThat(frame.anchor()).isEmpty();
        assertThat(frame.event().affected()).isEqualTo("林舟的家人");
        assertThat(frame.needs().getFirst().alternate()).isEmpty();
        assertThat(frame.standalone()).contains("林舟的家人");
    }

    @Test void wholeBookRestoresOpenToolsOnlyWhenUnguarded() {
        for (boolean guarded : List.of(true, false)) {
            var scope = new ResolvedScope(1L, ScopeLevel.WHOLE_BOOK, 3L, "书", 2, guarded, 8,
                    null, null, ZoneOffset.UTC, UUID.randomUUID());
            var question = new ReadingAgentRequest(null, scope.requestId(), "请结合各章分析结局", null, null);
            assertThat(GuardedReading.plan(scope, question)).isEqualTo(guarded ? GuardedReading.FACT : GuardedReading.OPEN);
        }
    }

    @Test void malformedDraftCannotBePublishedAsPlainText() {
        for (String raw : List.of("晨雾笼罩港口。[C2]", "渔船驶出海湾。[C9]", "UNKNOWN", "{}{}")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> StructuredOutput.object(raw, 8192, "claims"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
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

}
