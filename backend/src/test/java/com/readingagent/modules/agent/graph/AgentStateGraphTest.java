package com.readingagent.modules.agent.graph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.readingagent.modules.agent.budget.AgentBudgetExceededException;
import com.readingagent.modules.agent.budget.AgentBudgetSpec;
import com.readingagent.modules.agent.budget.AgentRunBudget;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class AgentStateGraphTest {

    private static final class LoopState {
        int attempts;
        boolean satisfied;
    }

    @Test
    void executesConditionalReflectionLoopAndEmitsLiveStepTraces() {
        AgentStateGraph<LoopState> graph = AgentStateGraph.<LoopState>builder()
                .node("fetch", state -> {
                    state.attempts++;
                    return "attempt " + state.attempts;
                })
                .node("reflect", state -> {
                    state.satisfied = state.attempts >= 2;
                    return state.satisfied ? "enough evidence" : "retry once";
                })
                .node("finalize", state -> "done")
                .entry("fetch")
                .edge("fetch", "reflect")
                .conditionalEdge("reflect", state -> state.satisfied ? "finalize" : "fetch")
                .edge("finalize", AgentStateGraph.END)
                .build();

        List<String> observed = new ArrayList<>();
        AgentStateGraph.ExecutionResult<LoopState> result = graph.run(
                new LoopState(),
                step -> observed.add(step.nodeName() + ":" + step.summary()));

        assertThat(result.state().attempts).isEqualTo(2);
        assertThat(result.steps()).hasSize(5);
        assertThat(observed).containsExactly(
                "fetch:attempt 1",
                "reflect:retry once",
                "fetch:attempt 2",
                "reflect:enough evidence",
                "finalize:done");
    }

    @Test
    void protectsAgainstInfiniteCyclesViaMaxTransitions() {
        AgentStateGraph<LoopState> cyclic = AgentStateGraph.<LoopState>builder()
                .node("spin", state -> {
                    state.attempts++;
                    return "spin";
                })
                .entry("spin")
                .edge("spin", "spin")
                .maxTransitions(4)
                .build();

        assertThatThrownBy(() -> cyclic.run(new LoopState()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("max transitions (4)");
    }

    @Test
    void enforcesThreadSafeToolBudgetUnderConcurrentVirtualThreads() throws Exception {
        AgentRunBudget budget = new AgentRunBudget(new AgentBudgetSpec(10, 3, 10_000));
        CountDownLatch ready = new CountDownLatch(8);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();

        ReadOnlyAgentTool<Integer, Integer> slowRead = input -> {
            try {
                Thread.sleep(30);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return input;
        };

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                int id = i;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        budget.call(slowRead, id);
                        succeeded.incrementAndGet();
                    } catch (AgentBudgetExceededException exceeded) {
                        rejected.incrementAndGet();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }));
            }
            ready.await();
            start.countDown();
            for (Future<?> future : futures) {
                future.get();
            }
        }

        assertThat(succeeded.get()).isEqualTo(3);
        assertThat(rejected.get()).isEqualTo(5);
        assertThat(budget.toolCalls()).isEqualTo(3);
        assertThat(budget.steps()).isEqualTo(3);
    }
}
