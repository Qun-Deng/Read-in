package com.readingagent.modules.agent.budget;

import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentRunBudgetTest {
    @Test
    void enforcesStepToolCallAndReadOnlyBudgets() {
        AgentRunBudget run = new AgentRunBudget(new AgentBudgetSpec(2, 5, 10_000));
        ReadOnlyAgentTool<String, String> read = value -> value.toUpperCase();

        assertThat(run.call(read, "echo")).isEqualTo("ECHO");
        assertThat(run.call(read, "again")).isEqualTo("AGAIN");
        assertThatThrownBy(() -> run.step())
                .isInstanceOf(AgentBudgetExceededException.class)
                .hasMessage("Step budget exceeded");

        AgentRunBudget toolBudget = new AgentRunBudget(new AgentBudgetSpec(5, 1, 10_000));
        toolBudget.call(read, "one");
        assertThatThrownBy(() -> toolBudget.call(read, "two"))
                .isInstanceOf(AgentBudgetExceededException.class)
                .hasMessage("Tool-call budget exceeded");

        AgentRunBudget writeBudget = new AgentRunBudget(new AgentBudgetSpec(2, 2, 10_000));
        ReadOnlyAgentTool<String, String> write = new ReadOnlyAgentTool<>() {
            @Override
            public String execute(String input) {
                return input;
            }

            @Override
            public boolean readOnly() {
                return false;
            }
        };
        assertThatThrownBy(() -> writeBudget.call(write, "blocked"))
                .isInstanceOf(AgentBudgetExceededException.class)
                .hasMessageContaining("read-only");
    }

    @Test
    void enforcesTheDeadlineBeforeAndAfterToolExecution() {
        MutableClock clock = new MutableClock();
        AgentRunBudget run = new AgentRunBudget(new AgentBudgetSpec(4, 2, 1000), clock);
        ReadOnlyAgentTool<String, String> slow = value -> {
            clock.advanceMillis(1000);
            return value;
        };

        assertThatThrownBy(() -> run.call(slow, "value"))
                .isInstanceOf(AgentBudgetExceededException.class)
                .hasMessage("Agent time budget exceeded");
    }

    private static final class MutableClock extends Clock {
        private Instant instant = Instant.parse("2026-12-06T00:00:00Z");

        void advanceMillis(long millis) {
            instant = instant.plusMillis(millis);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
