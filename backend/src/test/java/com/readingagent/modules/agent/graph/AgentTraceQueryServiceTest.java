package com.readingagent.modules.agent.graph;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AgentTraceQueryServiceTest {

    @Test
    void replayShowsTheSameUserFacingStepsAsTheLiveTrace() {
        assertThat(AgentTraceQueryService.isReplayableStep("tool:search_passages")).isTrue();
        assertThat(AgentTraceQueryService.isReplayableStep("tool:search_web")).isTrue();
        assertThat(AgentTraceQueryService.isReplayableStep("resolve_scope")).isFalse();
        assertThat(AgentTraceQueryService.isReplayableStep("hydrate_context")).isFalse();
        assertThat(AgentTraceQueryService.isReplayableStep(null)).isFalse();
    }
}
