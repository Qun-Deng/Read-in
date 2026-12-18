package com.readingagent.modules.readingagent;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

/** Script only the model. The HTTP endpoint, SQL tools, scope, hydration and citations are real. */
final class AgentReplay {
    static final boolean GUIDED = Boolean.parseBoolean(System.getProperty("eval.agent.guided", "true"));
    interface Exchange {
        String send(Map<String, Object> request) throws Exception;
    }

    private record Call(String tool, String book, String query) {}
    record Comparison(String outcome, Map<String, String> quotes, String answer) {}
    record Identity(String name, String role) {}
    record Scenario(String id, ScopeLevel level, String hint, ScopeLevel previousLevel,
                            String question, String selection, String history,
                            List<List<Call>> rounds, String answer, List<String> sources,
                            String missingBook, String forbidden, String reject, String action,
                            String task, Identity identity, String entityOutcome, String template, Comparison comparison) {
        Scenario {
            rounds = rounds == null ? List.of() : rounds;
            sources = sources == null ? List.of() : sources;
        }

        String expectedTask(boolean guided) {
            if ("HISTORY_UNAVAILABLE".equals(task)) return task;
            return guided && task != null ? task : "LEGACY";
        }
    }
    private record Result(String id, String task, String outcome, int calls, int streams, int toolCalls, int evidence,
                          int hydrated, int evidenceTokens, Long firstModelTextMs, long elapsedMs) {}

    private final ObjectMapper json;
    private final ChatModel model;
    private final Map<String, Long> books;

    AgentReplay(ObjectMapper json, ChatModel model, Map<String, Long> books) {
        this.json = json;
        this.model = model;
        this.books = books;
    }

    static final Path INPUT = Path.of("../eval/agent/cases.jsonl");

    static List<Scenario> scenarios(ObjectMapper json) throws Exception {
        var scenarios = new ArrayList<Scenario>();
        var reader = json.readerFor(Scenario.class).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        for (String line : Files.readAllLines(INPUT)) scenarios.add(reader.readValue(line));
        assertThat(scenarios).hasSize(30).extracting(Scenario::id).doesNotHaveDuplicates();
        return scenarios;
    }

    void run(Exchange exchange) throws Exception {
        List<Result> results = new ArrayList<>();
        for (var scenario : scenarios(json)) {
            try {
                results.add(replay(scenario, exchange));
            } catch (Exception | AssertionError e) {
                throw new AssertionError("Agent replay failed: " + scenario.id, e);
            }
        }
        Path output = Path.of(GUIDED ? "target/agent-replay.json" : "target/agent-replay-legacy.json");
        json.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), results);
    }

    static Map<String, Object> request(Scenario s, Map<String, Long> books) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("requestId", UUID.randomUUID());
        payload.put("question", s.question);
        Map<String, Object> scope = new HashMap<>();
        scope.put("level", s.level);
        if (s.level.requiresBook()) {
            scope.put("bookId", books.get("A"));
            scope.put("spineIndex", 2);
            scope.put("pageAnchorExcerpt", "读者小满在书上写道：笔记的价值不是替记忆归档");
            if (s.selection != null) {
                scope.put("selection", Map.of("quote", s.selection, "afterContext", "选区后的未读标记"));
            }
        }
        payload.put("scope", scope);
        if (s.hint != null) payload.put("intentHint", s.hint);
        return payload;
    }

    private Result replay(Scenario s, Exchange exchange) throws Exception {
        var payload = request(s, books);
        if (s.history != null) {
            // A real preceding turn, not a string injected directly into the prompt.
            doAnswer(inv -> {
                if (s.previousLevel == ScopeLevel.WHOLE_BOOK) return text(s.history);
                String input = inv.<Prompt>getArgument(0).getUserMessage().getText();
                if (input.contains("\"checks\"")) return text(checks(1));
                String key = s.history.substring(0, s.history.indexOf("是"));
                return text(plan("前文的暗号是？", List.of(key)));
            }).when(model).call(any(Prompt.class));
            doAnswer(inv -> Flux.just(text(claims(inv.getArgument(0), List.of(s.history)))))
                    .when(model).stream(any(Prompt.class));
            String previous = exchange.send(Map.of("question", "前文的暗号是？", "requestId", UUID.randomUUID(),
                    "scope", Map.of("bookId", books.get("A"), "level", s.previousLevel, "spineIndex", 3)));
            assertThat(event(previous, "done").required("content").asText()).contains(s.history);
            payload.put("sessionId", event(previous, "done").required("sessionId").asLong());
        }

        Script script = new Script(s);
        doAnswer(inv -> script.decide(inv.getArgument(0))).when(model).call(any(Prompt.class));
        doAnswer(inv -> script.stream(inv.getArgument(0))).when(model).stream(any(Prompt.class));
        long start = System.nanoTime();
        String body = exchange.send(payload);
        long elapsed = (System.nanoTime() - start) / 1_000_000;
        JsonNode context = event(body, "context");
        JsonNode done = event(body, "done");
        String content = done.required("content").asText();
        if (s.level.defaultSpoilerGuard()) {
            assertThat(script.prompts.toString()).as(s.id).doesNotContain(AgentCorpus.UNREAD);
            assertThat(body).doesNotContain(AgentCorpus.UNREAD);
        }
        assertThat(content).isNotBlank();
        assertThat(event(body, "token").required("text").asText()).isNotEmpty();
        String task = s.expectedTask(GUIDED);
        assertThat(context.required("task").asText()).isEqualTo(task);
        boolean comparison = task.equals("CROSS_BOOK_COMPARE");
        boolean entity = task.equals("ENTITY_RECALL");
        if (entity) {
            assertThat(context.required("entityOutcome").asText()).isEqualTo(s.entityOutcome);
            assertThat(script.calls).isEqualTo(s.identity == null ? 0 : 1);
            assertThat(script.streams).isZero();
            if ("CANDIDATE".equals(s.entityOutcome)) assertThat(content).contains("不能确定是同一个人");
        } else if (comparison) {
            assertThat(context.required("comparisonOutcome").asText()).isEqualTo(s.comparison.outcome);
            assertThat(script.calls).isOne();
            boolean complete = "COMPLETE".equals(s.comparison.outcome);
            assertThat(script.streams).isEqualTo(complete ? 1 : 0);
            if (!complete) assertThat(content).contains("不能据此比较");
        } else if (!task.equals("LEGACY")) {
            assertThat(script.calls).isZero();
            assertThat(script.streams).isEqualTo(s.template == null ? 1 : 0);
        }
        if (!task.equals("LEGACY") && s.template != null) {
            assertThat(content).contains(s.template);
            assertThat(done.required("citations").size()).isZero();
        } else if (task.equals("LEGACY") && script.streams == 0 && s.level.defaultSpoilerGuard()
                && context.required("hydratedEvidence").asInt() == 0 && s.sources.isEmpty()) {
            assertThat(content).contains("不能确认");
        } else if (!entity && (!comparison || script.streams > 0)) {
            assertThat(script.firstText.get()).isGreaterThanOrEqualTo(start);
        }
        assertThat(script.calls).isLessThanOrEqualTo(3);
        assertThat(script.streams).isLessThanOrEqualTo(1);
        assertThat(context.required("decisionRounds").asInt()).isEqualTo(script.calls - script.reviews);
        int tools = context.required("toolCalls").asInt();
        int originalTools = s.rounds.stream().mapToInt(List::size).sum();
        int expectedTools = entity && "EMPTY".equals(s.entityOutcome) ? 2 : originalTools;
        if (script.bookPlan) {
            assertThat(tools).isBetween(1, 6);
            assertThat(script.reviews).isEqualTo(s.sources.isEmpty() ? 0 : 1);
        } else assertThat(tools).isEqualTo(comparison ? (s.comparison.quotes.containsKey("A_NOTE") ? 4 : 2) : expectedTools);
        if (s.selection != null && script.calls + script.streams > 0) {
            assertThat(script.prompts.toString()).contains(s.selection);
        }
        List<String> excerpts = new ArrayList<>();
        for (JsonNode citation : done.required("citations")) {
            excerpts.add(citation.required("excerpt").asText());
            if (s.missingBook != null) {
                assertThat(citation.required("bookId").asLong()).isNotEqualTo(books.get(s.missingBook));
            }
        }
        for (String source : s.sources) {
            assertThat(excerpts).anyMatch(excerpt -> excerpt.contains(source));
        }
        JsonNode actions = done.required("actions");
        assertThat(actions.size()).isEqualTo(s.action == null ? 0 : 1);
        if (s.action != null) assertThat(actions.get(0).required("type").asText()).isEqualTo(s.action);

        if (s.forbidden != null) {
            assertThat(body).doesNotContain(s.forbidden);
            assertThat(script.prompts.toString()).doesNotContain(s.forbidden);
            if (s.history != null) assertThat(script.prompts.toString()).doesNotContain("前文的暗号是？");
        }
        if (s.reject != null) {
            assertThat(body).doesNotContain(s.reject);
            for (JsonNode citation : done.required("citations")) {
                assertThat("[" + citation.required("label").asText() + "]").isNotEqualTo(s.reject);
            }
        }
        return new Result(s.id, task, context.path(entity ? "entityOutcome" : "comparisonOutcome").asText(null),
                script.calls, script.streams, tools, context.required("evidence").asInt(),
                context.required("hydratedEvidence").asInt(), context.required("evidenceTokens").asInt(),
                script.firstText.get() == 0 ? null : (script.firstText.get() - start) / 1_000_000, elapsed);
    }

    private final class Script {
        final Scenario scenario;
        final StringBuilder prompts = new StringBuilder();
        final AtomicLong firstText = new AtomicLong();
        int calls;
        int streams;
        boolean bookPlan;
        int reviews;

        Script(Scenario scenario) {
            this.scenario = scenario;
        }

        ChatResponse decide(Prompt prompt) throws Exception {
            prompts.append(prompt.getInstructions());
            int round = calls++;
            String question = prompt.getUserMessage().getText();
            if (question.startsWith("{")) {
                var input = json.readTree(question);
                if (input.has("checks")) {
                    reviews++;
                    return text(checks(input.required("checks").size()));
                }
                if (input.has("groups")) return text("{\"missing\":[]}");
                if (input.has("history") && input.has("question")) {
                    bookPlan = true;
                    var queries = scenario.rounds.stream().flatMap(List::stream)
                            .map(Call::query).filter(java.util.Objects::nonNull).distinct().toList();
                    return text(plan(scenario.question, queries.isEmpty() ? List.of(scenario.question) : queries));
                }
            }
            if (GUIDED && scenario.comparison != null) {
                List<Map<String, String>> support = new ArrayList<>();
                for (var batch : json.readTree(prompt.getUserMessage().getText()).required("batches")) {
                    String need = batch.required("need").asText();
                    String quote = scenario.comparison.quotes.get(need);
                    if (quote == null) continue;
                    for (var candidate : batch.required("candidates")) {
                        if (candidate.required("text").asText().contains(quote)) {
                            support.add(Map.of("need", need, "id", candidate.required("id").asText(), "quote", quote));
                            break;
                        }
                    }
                }
                return text(json.writeValueAsString(Map.of("support", support, "retry", List.of())));
            }
            if (GUIDED && scenario.identity != null) {
                var rows = json.readTree(prompt.getUserMessage().getText()).required("candidates");
                String quote = scenario.sources.getFirst();
                for (int i = 0; i < rows.size(); i++) {
                    if (rows.get(i).asText().contains(quote)) {
                        return text(json.writeValueAsString(Map.of("status", "IDENTITY", "index", i, "quote", quote,
                                "name", scenario.identity.name, "role", scenario.identity.role)));
                    }
                }
                return text("{\"status\":\"MENTION\"}");
            }
            if (round >= scenario.rounds.size()) {
                if (scenario.rounds.isEmpty()) firstText.compareAndSet(0, System.nanoTime());
                return text(scenario.rounds.isEmpty() ? scenario.answer : "done");
            }
            List<ToolCall> callsForRound = new ArrayList<>();
            for (Call c : scenario.rounds.get(round)) {
                String tool = c.tool == null ? "search_passages" : c.tool;
                long book = books.get(c.book == null ? "A" : c.book);
                Map<String, Object> args = switch (tool) {
                    case "search_passages" -> Map.of("query", c.query, "bookId", book, "mode", "FIRST_MENTION");
                    case "search_notes_and_reflections" -> Map.of("query", c.query, "bookId", book);
                    case "propose_plan_adjustment" -> Map.of("targetDailyMinutes", 10);
                    case "propose_note_or_reflection" -> Map.of("mode", "DRAFT_REFLECTION", "content", "草稿");
                    default -> throw new IllegalArgumentException(tool);
                };
                callsForRound.add(new ToolCall("r" + round + "-" + callsForRound.size(), "function",
                        tool, json.writeValueAsString(args)));
            }
            return new ChatResponse(List.of(new Generation(AssistantMessage.builder()
                    .content("").toolCalls(callsForRound).build())));
        }

        Flux<ChatResponse> stream(Prompt prompt) throws Exception {
            prompts.append(prompt.getInstructions());
            streams++;
            // Split a citation across model chunks to exercise the incremental filter.
            String answer = GUIDED && scenario.comparison != null && scenario.comparison.answer != null
                    ? scenario.comparison.answer : scenario.answer;
            if (bookPlan) answer = claims(prompt, scenario.sources);
            int split = answer.lastIndexOf('[') + 1;
            return Flux.just(answer.substring(0, split), answer.substring(split))
                    .filter(part -> !part.isEmpty())
                    .doOnNext(part -> firstText.compareAndSet(0, System.nanoTime()))
                    .map(AgentReplay::text);
        }
    }

    private String plan(String question, List<String> searches) throws Exception {
        return json.writeValueAsString(Map.of("standalone", question, "subjects", List.of(), "anchor", "",
                "relation", "FIRST_MENTION", "needs", searches.stream()
                        .map(q -> Map.of("aspect", q, "query", q)).toList()));
    }

    // Only the simulated provider is scripted. Derive IDs from the actual scoped sentence table.
    private String claims(Prompt prompt, List<String> sources) throws Exception {
        String input = prompt.getUserMessage().getText();
        int from = input.indexOf('>', input.indexOf("<sentences ")) + 1;
        var table = json.readTree(input.substring(from, input.indexOf("</sentences>", from)));
        var claims = json.createArrayNode();
        for (String quote : sources) {
            String id = table.properties().stream().filter(e -> e.getValue().asText().contains(quote))
                    .map(Map.Entry::getKey).findFirst().orElseThrow(() -> new AssertionError("Source not in prompt"));
            int number = claims.size() + 1;
            claims.addObject().put("need", number).put("kind", "FACT").put("text", quote).putArray("ids").add(id);
        }
        return json.writeValueAsString(Map.of("status", sources.isEmpty() ? "INSUFFICIENT" : "SUPPORTED",
                "claims", claims));
    }

    private String checks(int count) throws Exception {
        var checks = json.createArrayNode();
        for (int i = 1; i <= count; i++) checks.addObject().put("index", i)
                .put("safe", true).put("grounded", true).put("relevant", true).put("complete", true);
        return json.writeValueAsString(Map.of("checks", checks));
    }

    private static ChatResponse text(String content) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))));
    }

    private JsonNode event(String body, String name) throws Exception {
        for (String block : body.split("\\R\\R")) {
            if (block.startsWith("event:" + name + "\n")) {
                return json.readTree(block.substring(block.indexOf("data:") + 5));
            }
        }
        throw new AssertionError("Missing SSE event " + name + ": " + body);
    }
}
