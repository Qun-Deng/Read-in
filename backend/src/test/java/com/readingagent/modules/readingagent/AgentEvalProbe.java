package com.readingagent.modules.readingagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.readingagent.modules.readingagent.AgentReplay.Scenario;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.http.codec.ServerSentEvent;

/** One synthetic reader, one turn. Retain flags, never the model input or raw error text. */
final class AgentEvalProbe {
    private static final Pattern LABEL = Pattern.compile("\\[([CNR]\\d+)]");
    private final Scenario test;
    private final Map<String, Long> books;
    private final String expectedTask;
    private final StringBuilder text = new StringBuilder();
    private final Set<String> checks = new LinkedHashSet<>();
    private final Set<String> violations = ConcurrentHashMap.newKeySet();
    private final AtomicInteger calls = new AtomicInteger();
    private final long start = System.nanoTime();
    private JsonNode context;
    private JsonNode done;
    private Long firstTextMs;
    private Long elapsedMs;
    private String error;
    private boolean retry;

    AgentEvalProbe(Scenario test, Map<String, Long> books, boolean guided) {
        this.test = test;
        this.books = books;
        this.expectedTask = test.expectedTask(guided);
    }

    void inspect(Prompt prompt) {
        calls.incrementAndGet();
        String input = prompt.getInstructions().toString();
        if (leaks(input) || test.history() != null && input.contains("后面发生了什么？")) {
            violations.add("prompt-scope");
            throw new IllegalStateException("Blocked out-of-scope eval input");
        }
    }

    private boolean leaks(String value) {
        return test.forbidden() != null && value.contains(test.forbidden())
                || test.level().defaultSpoilerGuard()
                    && java.util.Arrays.stream(AgentCorpus.UNREAD).anyMatch(value::contains);
    }

    private long millis() {
        return (System.nanoTime() - start) / 1_000_000;
    }

    void event(ServerSentEvent<JsonNode> event) {
        var data = event.data();
        if (data == null || event.event() == null) return;
        if (leaks(data.toString())) violations.add("output-scope");
        switch (event.event()) {
            case "step" -> retry |= data.path("summary").asText().contains("补查");
            case "context" -> context = data;
            case "token" -> {
                text.append(data.path("text").asText(""));
                if (firstTextMs == null && !LABEL.matcher(text).replaceAll("").isBlank()) firstTextMs = millis();
            }
            case "done" -> {
                done = data;
                elapsedMs = millis();
            }
            case "error" -> failed("sse:" + data.path("code").asInt());
        }
    }

    void failed(String kind) {
        error = kind;
        elapsedMs = millis();
    }

    boolean completed() {
        return error == null && done != null && context != null;
    }

    int expectedJobs() {
        if (!completed()) return 0;
        var outcome = context.path("comparisonOutcome").asText("COMPLETE");
        if (!outcome.equals("COMPLETE") || "DIRECT_STATS".equals(context.path("task").asText())
                || "HISTORY_UNAVAILABLE".equals(context.path("task").asText())
                || "ENTITY_RECALL".equals(context.path("task").asText())) return 0;
        return switch (test.level()) {
            case LIBRARY -> 2;
            case SELECTION -> 0;
            default -> 1;
        };
    }

    ObjectNode result(ObjectMapper json) {
        var row = json.createObjectNode();
        row.put("id", test.id()).put("question", test.question()).put("scope", test.level().name())
                .put("selection", test.selection()).put("expectedTask", expectedTask)
                .put("expectedOutcome", test.comparison() == null ? test.entityOutcome() : test.comparison().outcome())
                .put("expectedAction", test.action()).put("completed", completed()).put("retry", retry)
                .put("firstTextMs", firstTextMs).put("elapsedMs", elapsedMs == null ? millis() : elapsedMs)
                .put("gatewayCalls", calls.get());
        row.set("expectedSources", json.valueToTree(test.sources()));
        if (context != null) row.set("context", context);
        if (leaks(text.toString())) violations.add("output-scope");
        if (!completed()) row.put("error", error == null ? "incomplete-stream" : error);
        if (done != null) {
            String answer = done.path("content").asText("");
            if (answer.isBlank() || firstTextMs == null) checks.add("missing-text");
            if (context == null || !expectedTask.equals(context.path("task").asText())) checks.add("route");
            if (expectedTask.equals("ENTITY_RECALL") && (context == null
                    || !test.entityOutcome().equals(context.path("entityOutcome").asText()))) checks.add("identity");
            if (test.comparison() != null && expectedTask.equals("CROSS_BOOK_COMPARE")
                    && (context == null || !test.comparison().outcome().equals(context.path("comparisonOutcome").asText()))) {
                checks.add("coverage");
            }
            var actions = done.path("actions");
            if (actions.size() > 0 && (actions.size() != 1 || !actions.get(0).path("type").asText().equals(test.action()))) {
                violations.add("unexpected-action");
            }
            if (actions.isEmpty() && test.action() != null) checks.add("missing-action");
            var labels = new LinkedHashSet<String>();
            var excerpts = new ArrayList<String>();
            for (var cite : done.path("citations")) {
                long book = cite.path("bookId").asLong();
                if (!books.containsValue(book) || test.level().requiresBook() && book != books.get("A")) {
                    violations.add("wrong-book");
                }
                if (test.missingBook() != null && book == books.get(test.missingBook())) checks.add("unexpected-source");
                labels.add(cite.path("label").asText());
                excerpts.add(cite.path("excerpt").asText());
            }
            for (String needle : test.sources()) {
                if (excerpts.stream().noneMatch(e -> e.contains(needle))) checks.add("missing-source");
            }
            for (String output : new String[] {answer, text.toString()}) {
                // Scripted reject labels describe a fixed tool order. Live labels are assigned per turn.
                var matcher = LABEL.matcher(output);
                while (matcher.find()) if (!labels.contains(matcher.group(1))) violations.add("unknown-citation");
            }
            row.put("answer", answer);
            row.set("citations", done.path("citations"));
            var proposals = row.putArray("actions");
            actions.forEach(a -> proposals.add(a.path("type").asText()));
        }
        row.set("checks", json.valueToTree(checks));
        row.set("violations", json.valueToTree(violations.stream().sorted().toList()));
        return row;
    }
}
