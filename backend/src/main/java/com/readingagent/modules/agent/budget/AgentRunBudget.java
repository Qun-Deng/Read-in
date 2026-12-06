package com.readingagent.modules.agent.budget;

import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import java.time.Clock;
import java.time.Instant;

public final class AgentRunBudget {
    private final AgentBudgetSpec spec;
    private final Clock clock;
    private final Instant deadline;
    private int steps;
    private int toolCalls;

    public AgentRunBudget(AgentBudgetSpec spec) {
        this(spec, Clock.systemUTC());
    }

    public AgentRunBudget(AgentBudgetSpec spec, Clock clock) {
        this.spec = spec;
        this.clock = clock;
        this.deadline = clock.instant().plusMillis(spec.timeoutMs());
    }

    public <I, O> O call(ReadOnlyAgentTool<I, O> tool, I input) {
        if (!tool.readOnly()) {
            throw new AgentBudgetExceededException("Agent loop only permits read-only tools");
        }
        step();
        if (++toolCalls > spec.maxToolCalls()) {
            throw new AgentBudgetExceededException("Tool-call budget exceeded");
        }
        O result = tool.execute(input);
        ensureTimeRemaining();
        return result;
    }

    public void step() {
        ensureTimeRemaining();
        if (++steps > spec.maxSteps()) {
            throw new AgentBudgetExceededException("Step budget exceeded");
        }
    }

    public int steps() {
        return steps;
    }

    public int toolCalls() {
        return toolCalls;
    }

    private void ensureTimeRemaining() {
        if (!clock.instant().isBefore(deadline)) {
            throw new AgentBudgetExceededException("Agent time budget exceeded");
        }
    }
}
