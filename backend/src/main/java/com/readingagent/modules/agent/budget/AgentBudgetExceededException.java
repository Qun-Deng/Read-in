package com.readingagent.modules.agent.budget;

public class AgentBudgetExceededException extends RuntimeException {

    public AgentBudgetExceededException(String message) {
        super(message);
    }
}
