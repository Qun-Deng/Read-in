package com.readingagent.modules.agent.graph;

/** Callback notified immediately after each StateGraph node finishes. */
@FunctionalInterface
public interface StepListener {
    void onStep(StepTrace step);

    static StepListener noop() {
        return step -> {};
    }
}
