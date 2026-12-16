package com.readingagent.modules.readingagent.engine;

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
    static final String PLAN="""
            {"needs":[{"aspect":"地点","query":"离开港口"},{"aspect":"起因","query":"启程原因","alternate":"离乡"}]}
            """;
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
        assertThat(EvidenceWorkflow.parse(PLAN)).hasSize(2);
        assertThat(EvidenceWorkflow.parse(PLAN.replace("离开港口","启程原因"))).isEmpty();
        assertThat(EvidenceWorkflow.parse(PLAN.replace("\"needs\"","\"bookId\":2,\"needs\""))).isEmpty();
        assertThat(EvidenceWorkflow.parse(PLAN.replace("离乡","<tool>"))).isEmpty();
        assertThat(EvidenceWorkflow.parse(PLAN+"{}")).isEmpty();
    }

    @Test void neverDisplaysUnboundReferencesOrInventedNumbers() throws Exception {
        var envelope=prompt();
        assertThat(GroundedClaims.bind(new ObjectMapper().readTree(ANSWER.replace("C1:S1","C8:S9")),envelope,2)).isEmpty();
        assertThat(GroundedClaims.bind(new ObjectMapper().readTree(ANSWER.replace("北港","2026年")),envelope,2)).hasSize(1);
        assertThat(run.registry.evidenceCount()).isOne();
    }

    @Test void acceptsUnambiguousIndexFormatsButNotInventedIds() throws Exception {
        var envelope=prompt();
        var mapper=new ObjectMapper();
        String indexed=ANSWER.replace("\"need\":1","\"need\":\"E1\"").replace("\"need\":2","\"need\":\"2\"");
        assertThat(GroundedClaims.bind(mapper.readTree(indexed),envelope,2)).hasSize(2);
        assertThat(GroundedClaims.bind(mapper.readTree(indexed.replace("\"E1\"","\"E0\"")),envelope,2)).hasSize(1);
        assertThat(GroundedClaims.bind(mapper.readTree(indexed.replace("C1:S1","C1:S88")),envelope,2)).isEmpty();
    }

    @Test void carriesOnlyPriorUserWordingForEllipticalQuestions() {
        var history=List.of(new HistoryMessage("USER","信件何时寄出？"),new HistoryMessage("ASSISTANT","不可信的猜测"));
        assertThat(FollowUpQuery.resolve(scope,"下一次联系在何时？",history).query()).contains("信件").doesNotContain("猜测");
        assertThat(FollowUpQuery.resolve(scope,"另外，下一次联系呢？",history).query()).doesNotContain("信件");
    }

    @Test void decisionCoversMultipleSentencesAndKeepsOnlyProvenClaims() {
        var model=mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
                new Generation(new AssistantMessage("{\"accepted\":[]}")))));
        String answer=GroundedClaims.verify(run,model,"地点和起因",prompt(),Flux.just(ANSWER)).blockLast();
        assertThat(answer).contains("北港","[C1]","其余部分").doesNotContain("探亲");
        verify(model,times(1)).call(any(Prompt.class));
    }

    @Test void acceptedParaphraseIsBoundToTheCitedSentences() {
        var model=mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(
                new Generation(new AssistantMessage("{\"accepted\":[2]}")))));
        var answer=GroundedClaims.verify(run,model,"地点和起因",prompt(),Flux.just(ANSWER)).blockLast();
        assertThat(answer).contains("探亲","[C1]").doesNotContain("其余部分");
    }

    @Test void resolvesChainedPronounsWithoutUsingHistoricAnswersAsFacts() {
        var history=List.of(new HistoryMessage("USER","李明是谁？"),new HistoryMessage("ASSISTANT","不确定"),
                new HistoryMessage("USER","他从哪里来？"),new HistoryMessage("ASSISTANT","无法确认"));
        assertThat(FollowUpQuery.resolve(scope,"他去了哪里？",history).names()).containsExactly("李明");
        assertThat(FollowUpQuery.resolve(scope,"换个话题，他是谁？",history).names()).isEmpty();
    }
}
