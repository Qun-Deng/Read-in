package com.readingagent.modules.ai.gateway;

/**
 * Semantic execution phase of an AI model invocation, used by the AI Gateway for
 * task/phase-level model routing, usage attribution, and budget soft-degradation.
 */
public enum AiPhase {
    DECISION(false),
    ASSESS(false),
    REWRITE(false),
    ANSWER(false),
    DIGEST(true),
    TITLE(true),
    MEMORY(true),
    EMBEDDING(false),
    GRAPH(true),
    PLAN(false),
    PROFILE(true),
    ECHO(true),
    OTHER(false);

    private final boolean background;

    AiPhase(boolean background) {
        this.background = background;
    }

    public boolean isBackground() {
        return background;
    }
}
