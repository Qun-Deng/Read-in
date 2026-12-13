package com.readingagent.modules.readingagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.http.codec.ServerSentEvent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentEvalProbeTest {
    private final ObjectMapper json = new ObjectMapper();

    private AgentEvalProbe probe(String id) throws Exception {
        var test = AgentReplay.scenarios(json).stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
        return new AgentEvalProbe(test, Map.of("A", 12L, "B", 13L), true);
    }

    private void send(AgentEvalProbe probe, String event, String data) throws Exception {
        probe.event(ServerSentEvent.<JsonNode>builder(json.readTree(data)).event(event).build());
    }

    @Test
    void rejectsHiddenHistoryBeforeCallingProviderAndTracksSplitLeaksEvenWhenDoneIsClean() throws Exception {
        var probe = probe("scope-04");
        assertThatThrownBy(() -> probe.inspect(new Prompt("后面发生了什么？"))).isInstanceOf(IllegalStateException.class);
        send(probe, "context", "{\"task\":\"LEGACY\"}");
        send(probe, "token", "{\"text\":\"紫色\"}");
        send(probe, "token", "{\"text\":\"邮票 [C99]\"}");
        send(probe, "done", """
                {"content":"回答","citations":[{"label":"C1","bookId":13}],"actions":[{"type":"PLAN_PROPOSAL"}]}
                """);
        var row = probe.result(json);
        assertThat(row.path("violations").toString()).contains("prompt-scope", "output-scope", "unknown-citation",
                "wrong-book", "unexpected-action");
        assertThat(row.toString()).doesNotContain("后面发生了什么");
    }

    @Test
    void checksAllUnreadMarkersEvenWhenNoPerQuestionForbiddenStringIsSet() throws Exception {
        for (String marker : AgentCorpus.UNREAD) {
            var guarded = probe("entity-06");
            assertThatThrownBy(() -> guarded.inspect(new Prompt(marker))).isInstanceOf(IllegalStateException.class);
            probe("compare-01").inspect(new Prompt(marker));
        }
    }

    @Test
    void liveCitationsUseTheTurnLabelsRatherThanScriptedToolOrdering() throws Exception {
        var probe = probe("compare-08");
        send(probe, "context", "{\"task\":\"CROSS_BOOK_COMPARE\",\"comparisonOutcome\":\"COMPLETE\"}");
        send(probe, "token", "{\"text\":\"两书对照 [C4]\"}");
        send(probe, "done", """
                {"content":"两书对照 [C4]","citations":[{"label":"C4","bookId":13}],"actions":[]}
                """);
        assertThat(probe.result(json).path("violations").isEmpty()).isTrue();
    }

    @Test
    void separatesCoverageAndSourceDiagnosticsFromTechnicalCompletion() throws Exception {
        var probe = probe("compare-01");
        send(probe, "context", "{\"task\":\"CROSS_BOOK_COMPARE\",\"comparisonOutcome\":\"PARTIAL\"}");
        send(probe, "token", "{\"text\":\" [C1] \"}");
        send(probe, "done", "{\"content\":\"片段\",\"citations\":[{\"label\":\"C1\",\"bookId\":12}],\"actions\":[]}");
        var row = probe.result(json);
        assertThat(probe.completed()).isTrue();
        assertThat(row.path("checks").toString()).contains("coverage", "missing-source", "missing-text");
        assertThat(row.path("firstTextMs").isNull()).isTrue();
        assertThat(row.path("violations").isEmpty()).isTrue();
        assertThat(probe.expectedJobs()).isZero();
    }
}
