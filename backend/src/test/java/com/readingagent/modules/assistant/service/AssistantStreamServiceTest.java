package com.readingagent.modules.assistant.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.graph.AgentTraceRecorder;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.assistant.agent.AssistantSkill;
import com.readingagent.modules.assistant.model.AssistantContext;
import com.readingagent.modules.assistant.model.AssistantQuestionRequest;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

@SuppressWarnings("deprecation")
class AssistantStreamServiceTest {
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void workerOwnsDeferredSubscriptionAndTerminalWritesEvenWhenTheProviderTruncates(boolean truncated)
            throws Exception {
        var store = mock(AssistantConversationStore.class);
        var skill = mock(AssistantSkill.class);
        var trace = mock(AgentTraceRecorder.class);
        var id = UUID.randomUUID();
        var turn = new AssistantConversationStore.Turn(11L, id, 12L, 13L, "PENDING", null);
        when(store.startTurn(7L, null, id, "question")).thenReturn(turn);
        when(trace.startRun(7L, 11L, id, "ASSISTANT", "AUTO")).thenReturn(14L);
        when(skill.gather(any(), any(), anyString(), anyList(), any(), any(), any()))
                .thenReturn(new AssistantSkill.Gathered(new AssistantContext(List.of(), List.of()), false, 0));
        var subscription = new AtomicReference<AiCallContext.Snapshot>();
        var settlement = new AtomicReference<AiCallContext.Snapshot>();
        var writer = new AtomicReference<Thread>();
        var owner = new AtomicReference<Long>();
        var releases = new AtomicInteger();
        var stub = doAnswer(call -> {
            settlement.set(AiCallContext.currentOrNull());
            owner.set(UserContext.getUserId());
            writer.set(Thread.currentThread());
            return null;
        }).when(store);
        if (truncated) stub.fail(7L, turn, "BusinessException");
        else stub.complete(7L, turn, "answer", List.of(), List.of());

        try (var pool = Executors.newSingleThreadExecutor()) {
            var service = new AssistantStreamService(store, skill, (question, history, context) -> Flux.defer(() -> {
                subscription.set(AiCallContext.current());
                var tokens = Flux.just("answer").publishOn(Schedulers.parallel());
                return truncated ? tokens.concatWith(Flux.error(new BusinessException(422, "truncated"))) : tokens;
            }), null, Optional.empty(), Optional.of(trace), Optional.empty(), pool, 5000);
            var parent = AiCallContext.Snapshot.empty().withTaskKind("TEST");
            AiCallContext.runWith(parent, () -> service.start(7L, new AssistantQuestionRequest(null, id, "question"),
                    ZoneOffset.UTC, releases::incrementAndGet));
            var worker = pool.submit(Thread::currentThread).get(3, TimeUnit.SECONDS);
            assertThat(writer.get()).isSameAs(worker);
            assertThat(owner.get()).isEqualTo(7L);
            assertThat(settlement.get()).isEqualTo(parent.withRun(14L, 11L, id)).isEqualTo(subscription.get());
            assertThat(pool.submit(AiCallContext::currentOrNull).get()).isNull();
            assertThat(pool.submit(UserContext::getUserId).get()).isNull();
            assertThat(releases.get()).isOne();
            if (truncated) verify(store, never()).complete(eq(7L), any(), any(), anyList(), anyList());
            else verify(store, never()).fail(eq(7L), any(), any());
        }
    }
}
