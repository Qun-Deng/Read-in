package com.readingagent.modules.readingagent.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.graph.AgentTraceRecorder;
import com.readingagent.modules.agent.graph.StepListener;
import com.readingagent.modules.agent.graph.StepTrace;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.memory.service.MemoryService;
import com.readingagent.modules.readingagent.context.EvidenceRegistry;
import com.readingagent.modules.readingagent.context.PromptEnvelope;
import com.readingagent.modules.readingagent.engine.ReadingAgentEngine;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import com.readingagent.modules.readingagent.task.TaskRouter.Task;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

class ReadingAgentStreamServiceTest {
    private final AgentConversationStore store = mock(AgentConversationStore.class);
    private final ReadingAgentEngine engine = mock(ReadingAgentEngine.class);
    private final AgentTraceRecorder traces = mock(AgentTraceRecorder.class);
    private final MemoryService memory = mock(MemoryService.class);
    private final UUID id = UUID.randomUUID();
    private final ReadingAgentRequest request = new ReadingAgentRequest(null, id, "问题", null, null);

    @Test
    void rejectedSubmissionNeverTouchesTheDatabaseOrAcquiresAPermit() {
        var service = new ReadingAgentStreamService(store, engine, Optional.of(memory), Optional.of(traces),
                Optional.empty(), command -> { throw new RejectedExecutionException(); }, 5000);
        service.start(7, request, ZoneOffset.UTC, () -> { throw new AssertionError("premature admission"); });
        verifyNoInteractions(engine, store, traces, memory);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void reactiveSignalsSettleOnTheOwningWorkerAndGuardedAnswersNeverScheduleMemory(boolean failed) {
        var scope = new ResolvedScope(7L, ScopeLevel.READ_SO_FAR, 4L, "书", 1, true, 1, null, null,
                ZoneOffset.UTC, id);
        var turn = new AgentConversationStore.Turn(2L, id, 3L, 5L, "BOOK", null, null);
        when(engine.resolveScope(7, request, ZoneOffset.UTC)).thenReturn(scope);
        when(store.startTurn(scope, request)).thenReturn(turn);
        when(traces.startRun(eq(7L), eq(2L), eq(id), anyString(), anyString())).thenReturn(11L);
        var execution = mock(ReadingAgentEngine.ExecutionResult.class);
        when(execution.task()).thenReturn(Task.EXPLAIN_SELECTION);
        when(execution.scope()).thenReturn(scope);
        when(execution.registry()).thenReturn(new EvidenceRegistry());
        when(execution.envelope()).thenReturn(new PromptEnvelope("", "", List.of(), 0, "test"));
        when(engine.execute(eq(scope), eq(2L), eq(request), anyList(), eq(3L), isNull(), any(), any(), anyLong()))
                .thenAnswer(invocation -> {
                    StepListener listener = invocation.getArgument(6);
                    var token = Flux.just("片段").publishOn(Schedulers.parallel())
                            .doOnNext(text -> listener.onStep(new StepTrace(1, "claim:assess", "核验", 1)));
                    when(execution.tokenStream()).thenReturn(failed
                            ? token.concatWith(Flux.error(new BusinessException(422, "截断"))) : token);
                    return execution;
                });
        var calls = new CopyOnWriteArrayList<String>();
        Runnable record = () -> calls.add(UserContext.getUserId() + ":" + AiCallContext.current().runId()
                + ":" + Schedulers.isInNonBlockingThread());
        doAnswer(inv -> { record.run(); return null; }).when(traces).recordStep(eq(11L), eq(7L), any());
        doAnswer(inv -> { record.run(); return true; }).when(store).fail(eq(7L), eq(turn), anyString());
        doAnswer(inv -> { record.run(); return null; }).when(store)
                .complete(eq(7L), eq(turn), anyString(), anyList(), anyList(), any(), any());
        var service = new ReadingAgentStreamService(store, engine, Optional.of(memory), Optional.of(traces),
                Optional.empty(), Runnable::run, 5000);
        var releases = new AtomicInteger();
        service.start(7, request, ZoneOffset.UTC, () -> releases::incrementAndGet);
        assertThat(releases.get()).isOne();
        assertThat(calls).containsExactly("7:11:false", "7:11:false");
        if (failed) {
            verify(store).fail(7L, turn, "BusinessException:422");
        } else {
            verify(store).complete(7L, turn, "片段", List.of(), List.of(), null, null);
        }
        verifyNoInteractions(memory);
    }
}
