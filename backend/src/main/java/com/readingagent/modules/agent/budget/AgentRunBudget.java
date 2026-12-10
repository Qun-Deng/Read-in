package com.readingagent.modules.agent.budget;

import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import java.time.Clock;
import java.time.Instant;

/**
 * Thread-safe execution budget for a single agent run. Counter reservation is synchronized so
 * parallel virtual-thread tool calls stay strictly bounded while executing concurrently.
 */
public final class AgentRunBudget {
    private final AgentBudgetSpec spec;
    private final Clock clock;
    private final Instant deadline;
    private final Object lock = new Object();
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
        synchronized (lock) {
            ensureTimeRemaining();
            if (steps + 1 > spec.maxSteps()) {
                throw new AgentBudgetExceededException("Step budget exceeded");
            }
            if (toolCalls + 1 > spec.maxToolCalls()) {
                throw new AgentBudgetExceededException("Tool-call budget exceeded");
            }
            steps++;
            toolCalls++;
        }
        O result = tool.execute(input);
        ensureTimeRemaining();
        return result;
    }

    public void step() {
        synchronized (lock) {
            ensureTimeRemaining();
            if (steps + 1 > spec.maxSteps()) {
                throw new AgentBudgetExceededException("Step budget exceeded");
            }
            steps++;
        }
    }

    public boolean hasRemainingToolBudget() {
        synchronized (lock) {
            return steps < spec.maxSteps()
                    && toolCalls < spec.maxToolCalls()
                    && clock.instant().isBefore(deadline);
        }
    }

    public int steps() {
        synchronized (lock) {
            return steps;
        }
    }

    public int toolCalls() {
        synchronized (lock) {
            return toolCalls;
        }
    }

    private void ensureTimeRemaining() {
        if (!clock.instant().isBefore(deadline)) {
            throw new AgentBudgetExceededException("Agent time budget exceeded");
        }
    }
}
