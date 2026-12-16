package com.readingagent.modules.readingagent.engine;

import com.readingagent.modules.readingagent.context.EvidenceRegistry;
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
