package com.readingagent.modules.readingagent.engine;

import com.readingagent.modules.agent.graph.StepListener;
import com.readingagent.modules.agent.graph.StepTrace;
import com.readingagent.modules.readingagent.context.EvidenceRegistry;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.task.TaskRouter.Task;
import java.util.ArrayList;
import java.util.List;

/** Per-turn state. Workers only write to the synchronized evidence registry. */
final class RunState {
    final ResolvedScope scope;
    final Task task;
    final RunBudget budget;
    final EvidenceRegistry registry = new EvidenceRegistry();
    final List<StepTrace> steps = new ArrayList<>();
    private final StepListener listener;
    int decisions;
    int toolCalls;

    RunState(ResolvedScope scope, Task task, RunBudget budget, StepListener listener) {
        this.scope = scope;
        this.task = task;
        this.budget = budget;
        this.listener = listener;
    }

    void step(String node, String summary, long durationMs) {
        var trace = new StepTrace(steps.size() + 1, node, summary, durationMs);
        steps.add(trace);
        if (listener != null) listener.onStep(trace);
    }
}
