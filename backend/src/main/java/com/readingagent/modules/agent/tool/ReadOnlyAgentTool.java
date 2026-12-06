package com.readingagent.modules.agent.tool;

@FunctionalInterface
public interface ReadOnlyAgentTool<I, O> {

    O execute(I input);

    default boolean readOnly() {
        return true;
    }
}
