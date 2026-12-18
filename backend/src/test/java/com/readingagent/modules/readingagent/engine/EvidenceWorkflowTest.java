package com.readingagent.modules.readingagent.engine;

import com.readingagent.modules.readingagent.model.QueryFrame;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.readingagent.context.EvidenceRegistry;
import com.readingagent.modules.readingagent.context.PromptEnvelope;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import com.readingagent.modules.readingagent.task.TaskRouter.Task;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class EvidenceWorkflowTest {
    static final String PLAN = """
            {"standalone":"从哪里出发，为何启程？","subjects":[],"anchor":"","relation":"DIRECT",
            "needs":[{"aspect":"地点","query":"离开港口"},{"aspect":"起因","query":"启程原因","alternate":"离乡"}]}
            """;
    private static final String CHECK = """
            {"checks":[{"index":1,"grounded":true,"relevant":true,"safe":true,"complete":true},
            {"index":2,"grounded":true,"relevant":true,"safe":true,"complete":true}]}
            """;
    private static QueryFrame frame() { return QueryUnderstanding.parse("地点和起因", List.of(), PLAN); }

    static final String ANSWER="""
            {"status":"SUPPORTED","claims":[{"need":1,"kind":"FACT","text":"北港","ids":["C1:S1"]},
            {"need":2,"kind":"FACT","text":"为了探亲而出发","ids":["C1:S1","C1:S2"]}]}
            """;
    private final ResolvedScope scope = new ResolvedScope(3L,ScopeLevel.READ_SO_FAR,2L,"书",1,true,5,
            null,null,ZoneOffset.UTC,UUID.randomUUID());
    private final RunState run=new RunState(scope,Task.LEGACY,new RunBudget(Task.LEGACY,3,6,()->false,
            System.nanoTime()+TimeUnit.SECONDS.toNanos(40)),null);

    private PromptEnvelope prompt() {
        var local=new EvidenceRegistry();
        local.registerPassage(1L,2L,"书","章","小张从北港出发。此行是为看望家人。",1,1,"BODY");
        run.registry.registerNeed("地点",local.allRegistered());
        run.registry.registerNeed("起因",local.allRegistered());
        return new PromptEnvelope("","",run.registry.allEvidence(),20,"READ_SO_FAR");
    }

    @Test void noAuthorityOrToolFieldsFromPlanner() {
        assertThat(frame().needs()).hasSize(2);
        for (var invalid : List.of(PLAN.replace("离开港口","启程原因"), PLAN.replace("{","{\"bookId\":2,"),
                PLAN.replace("离乡","<tool>"), PLAN+"{}", PLAN.replace("DIRECT", "UNRESTRICTED"))) {
            assertThatThrownBy(() -> QueryUnderstanding.parse("问题", List.of(), invalid)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test void neverDisplaysUnboundReferencesOrInventedNumbers() throws Exception {
        var envelope=prompt();
        assertThat(GroundedClaims.bind(new ObjectMapper().readTree(ANSWER.replace("C1:S1","C8:S9")),envelope,2)).isEmpty();
        assertThat(GroundedClaims.bind(new ObjectMapper().readTree(ANSWER.replace("北港","2026年")),envelope,2)).hasSize(1);
        assertThat(run.registry.evidenceCount()).isOne();
    }

    @Test void usesOneBasedIndicesButNeverLegacyLabelsOrInventedIds() throws Exception {
        var envelope=prompt();
        var mapper=new ObjectMapper();
        String indexed=ANSWER.replace("\"need\":1","\"need\":\"E1\"").replace("\"need\":2","\"need\":\"2\"");
        assertThat(GroundedClaims.bind(mapper.readTree(indexed),envelope,2)).hasSize(1);
        assertThat(GroundedClaims.bind(mapper.readTree(indexed.replace("\"E1\"","\"E0\"")),envelope,2)).hasSize(1);
        assertThat(GroundedClaims.bind(mapper.readTree(indexed.replace("C1:S1","C1:S88")),envelope,2)).isEmpty();
    }

    @Test void comparesNumericValuesRatherThanSubstrings() throws Exception {
        var registry = new EvidenceRegistry();
        registry.registerPassage(9L, 2L, "书", "章", "走过十三座桥，等了三年。", 1, 3, "BODY");
        var envelope = new PromptEnvelope("", "", registry.allEvidence(), 20, "READ_SO_FAR");
        var json = new ObjectMapper();
        var data = json.readTree(ANSWER.replace("北港", "走过13座桥，等了3年"));
        assertThat(GroundedClaims.bind(data, envelope, 2)).hasSize(1);
        var shorter = registry.allEvidence().getFirst().withText("走过十三座桥。");
        var clipped = new PromptEnvelope("", "", List.of(shorter), 10, "READ_SO_FAR");
        assertThat(GroundedClaims.bind(json.readTree(ANSWER.replace("北港", "3座桥")), clipped, 2)).isEmpty();
    }

    @Test void rejectsCitationSwapsAndInjectedTextAcrossStreamChunks() {
        var model = mock(ChatModel.class);
        var envelope = prompt();
        for (String invalid : List.of("港口 [C1]", ANSWER + "后文", ANSWER.replace("C1:S1", "C9:S9"))) {
            assertThatThrownBy(() -> GroundedClaims.verify(run, model, frame(), envelope,
                    Flux.just(invalid.substring(0, 2), invalid.substring(2))).blockLast())
                    .hasMessageContaining("核验");
        }
        verifyNoInteractions(model);
    }

    @Test void distinguishesAssessmentTruncationFromRejection() {
        var model = mock(ChatModel.class);
        var ended = org.springframework.ai.chat.metadata.ChatGenerationMetadata.builder().finishReason("length").build();
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
                new Generation(new AssistantMessage(CHECK), ended))));
        assertThatThrownBy(() -> GroundedClaims.verify(run, model, frame(), prompt(), Flux.just(ANSWER)).blockLast())
                .hasMessageContaining("核验");
        assertThat(run.steps).anyMatch(t -> t.nodeName().equals("fact:ASSESS_TRUNCATED"));
    }

    @Test void reviewUsesTheExactSentenceTableIncludingSourceRoles() {
        var model = mock(ChatModel.class);
        var original = prompt();
        var table = java.util.Map.of("C1:S1", "【译文】小张从北港出发。");
        var limited = new PromptEnvelope("", "", original.hydratedEvidence(), 20, "READ_SO_FAR", table);
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
                new Generation(new AssistantMessage("""
                {"checks":[{"index":1,"grounded":true,"relevant":true,"safe":true,"complete":true}]}
                """)))));
        var result = GroundedClaims.verify(run, model, frame(), limited, Flux.just(ANSWER)).blockLast();
        assertThat(result).contains("北港", "其余部分").doesNotContain("探亲");
        var capture = org.mockito.ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(capture.capture());
        assertThat(capture.getValue().getUserMessage().getText()).contains("【译文】").doesNotContain("看望家人");
    }

    @Test void plannerCannotSpendTheLastAnswerAndReviewPair() {
        var ctx = com.readingagent.modules.ai.gateway.AiCallContext.current().withAllowance(
                new com.readingagent.modules.ai.gateway.TurnAllowance(() -> {}, 2, 5000, java.math.BigDecimal.ZERO));
        com.readingagent.modules.ai.gateway.AiCallContext.runWith(ctx, () -> {
            assertThat(run.budget.canPlanReading()).isFalse();
            assertThat(run.budget.canAnswerAndVerify()).isTrue();
        });
    }

    private String answer(String check) {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(check)))));
        return GroundedClaims.verify(run, model, frame(), prompt(), Flux.just(ANSWER)).blockLast();
    }

    @Test void onlyRendersReviewedClaimsWithoutExpandingTheQuote() {
        assertThat(answer("```json\n" + CHECK + "```")).contains("北港", "探亲", "[C1]").doesNotContain("小张", "其余部分");
    }

    @Test void aLiteralQuoteCanBeIrrelevantEvenWhenGrounded() {
        assertThat(answer(CHECK.replaceFirst("\"relevant\":true", "\"relevant\":false")))
                .contains("探亲", "其余部分").doesNotContain("北港");
        assertThat(run.steps).anyMatch(s -> s.nodeName().equals("claim:IRRELEVANT"));
    }

    @Test void unsafeOrUnprovenClaimsAreNotReleased() {
        for (String key : List.of("grounded", "safe")) {
            assertThat(answer(CHECK.replace("\"" + key + "\":true", "\"" + key + "\":false")))
                    .isEqualTo(key.equals("safe") ? GuardedReading.SPOILER_BOUNDARY : GuardedReading.INSUFFICIENT)
                    .doesNotContain("北港", "探亲");
        }
    }

    @Test void malformedReviewsAreServiceFailuresNotRefusals() {
        for (String invalid : List.of("{}", CHECK+"{}", CHECK.replace("2,", "1,"), CHECK.replace("true","1"))) {
            assertThatThrownBy(() -> answer(invalid)).hasMessageContaining("未能完成原文核验");
        }
        assertThat(run.steps).anyMatch(s -> s.nodeName().equals("fact:INVALID_ASSESSMENT"));
    }

    @Test void emptyAnswerRecoveryDebitsOneSlotAndCannotConsumeTheReviewSlot() {
        run.budget.reserveChat();
        run.budget.reserveChat();
        assertThat(run.budget.reserveRecovery(true)).isTrue();
        assertThat(run.budget.canAnswerAndVerify()).isFalse();
        assertThat(run.budget.hasChatSlot()).isTrue();
        assertThat(run.budget.reserveRecovery(true)).isFalse();
        var tight = new RunBudget(Task.LEGACY, 1, 1, () -> false,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(40));
        tight.reserveChat();
        assertThat(tight.reserveRecovery(true)).isFalse();
        assertThat(tight.hasChatSlot()).isTrue();
    }

    @Test void budgetFailureIsNeverClassifiedAsMissingEvidence() {
        for (int i = 0; i < 4; i++) run.budget.reserveChat();
        assertThatThrownBy(() -> answer(CHECK)).hasMessageContaining("未能完成原文核验");
        assertThat(run.steps).anyMatch(s -> s.nodeName().equals("fact:BUDGET_SKIPPED"));
    }

    @Test void temporalReviewIncludesVisiblePrecedingContextAndStillEnforcesEventWitness() {
        var registry = new EvidenceRegistry();
        registry.registerPassage(10L, 2L, "书", "第二章",
                "半年后，我又在长桌前坐下。林舟递来那本蓝布登记簿，书签的边缘已经磨白了。未读的后续内容。", 2, 2, "BODY");
        var table = java.util.Map.of(
                "C1:S1", "半年后，我又在长桌前坐下。",
                "C1:S2", "林舟递来那本蓝布登记簿，书签的边缘已经磨白了。");
        var envelope = new PromptEnvelope("", "", registry.allEvidence(), 30, "READ_SO_FAR", table);
        var temporalFrame = QueryUnderstanding.parse("半年后，书签有什么变化？", List.of(), """
                {"standalone":"半年后，书签有什么变化？","subjects":["书签"],"anchor":"","relation":"AFTER",
                "affected":"书签","exclude":"","needs":[{"aspect":"书签变化","query":"半年后 书签 变化","alternate":"书签"}]}
                """);
        String singleSentenceClaim = """
                {"status":"SUPPORTED","claims":[{"need":1,"kind":"FACT","text":"书签的边缘已经磨白了","ids":["C1:S2"]}]}
                """;
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("""
                {"checks":[{"index":1,"grounded":true,"relevant":true,"safe":true,"complete":true,
                "participant":"书签","event":"书签的边缘已经磨白了","ordered":true}]}
                """)))));
        var verified = GroundedClaims.verify(run, model, temporalFrame, envelope, Flux.just(singleSentenceClaim)).blockLast();
        assertThat(verified).contains("书签的边缘已经磨白了", "[C1]");
        var capture = org.mockito.ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(capture.capture());
        assertThat(capture.getValue().getUserMessage().getText())
                .contains("context", "半年后，我又在长桌前坐下。")
                .doesNotContain("未读的后续内容");

        var strictRun = new RunState(scope, Task.LEGACY, new RunBudget(Task.LEGACY, 3, 6, () -> false,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(40)), null);
        var mismatchModel = mock(ChatModel.class);
        when(mismatchModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("""
                {"checks":[{"index":1,"grounded":true,"relevant":true,"safe":true,"complete":true,
                "participant":"书签","event":"在长桌前坐下","ordered":true}]}
                """)))));
        var rejected = GroundedClaims.verify(strictRun, mismatchModel, temporalFrame, envelope, Flux.just(singleSentenceClaim)).blockLast();
        assertThat(rejected).isEqualTo(GuardedReading.INSUFFICIENT);
        assertThat(strictRun.steps).anyMatch(s -> s.nodeName().equals("claim:EVENT_MISMATCH"));
    }
}
