package com.readingagent.modules.agent.budget;

public record AgentBudgetSpec(int maxSteps, int maxToolCalls, long timeoutMs) {

    public AgentBudgetSpec {
        if (maxSteps < 1 || maxToolCalls < 1 || timeoutMs < 1) {
            throw new IllegalArgumentException("Agent budget values must be positive");
        }
    }
}
