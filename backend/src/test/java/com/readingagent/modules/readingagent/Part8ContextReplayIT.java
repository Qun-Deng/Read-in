package com.readingagent.modules.readingagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.readingagent.context.EvidenceRegistry;
import com.readingagent.modules.readingagent.context.GranularContextAssembler;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import com.readingagent.modules.readingagent.model.SelectionAnchor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Opt-in offline diagnostic. Rehydrate registered passage IDs from the isolated, pinned public fixture. */
class Part8ContextReplayIT {
    private final ObjectMapper json = new ObjectMapper();
    private record Sample(JsonNode input, JsonNode run) {}
    private static final class Stats {
        int cases, registered, before, control, after, improved, regressed;
    }

    @Test
    void replayPublicPassages() throws Exception {
        var root = Path.of(System.getenv("LOCALAPPDATA"), "Read-in", "readin-epub-v1", "runs",
                "p76-public", "B", "attempt-000001");
        var samples = new ArrayList<Sample>();
        var ids = new HashSet<Long>();
        for (String line : Files.readAllLines(Path.of("../eval/part7/dataset/cases.jsonl"))) {
            var input = json.readTree(line);
            String id = input.required("id").asText();
            if (!id.matches("(entity|explain|agent|spoiler)-[0-9]+") || input.at("/expect/evidence").isEmpty()) continue;
            var run = json.readTree(root.resolve(id + ".json").toFile());
            if (!run.path("status").asText().equals("DONE") || run.path("evidence").isEmpty()
                    || !List.of("SELECTION", "READ_SO_FAR").contains(run.at("/context/scopeLevel").asText())) continue;
            if (run.path("evidence").findValuesAsText("type").stream().anyMatch(t -> !"PASSAGE".equals(t))) continue;
            for (var e : run.path("evidence")) ids.add(e.required("sourceId").asLong());
            samples.add(new Sample(input,run));
        }
        assertTrue(!ids.isEmpty());
        var chunks = load(ids);
        var assembler = new GranularContextAssembler(json);
        var estimator = new JTokkitTokenCountEstimator();
        var totals = new TreeMap<String, Stats>();
        for (var sample : samples) {
            var run = sample.run;
            var input = sample.input;
            String id = input.path("id").asText();
            var pos = run.required("resolved");
            int spine = pos.required("spine").asInt(), end = pos.required("chunk").asInt();
            var chars = pos.get("visibleChars");
            var level = ScopeLevel.valueOf(run.at("/context/scopeLevel").asText());
            var quote = input.at("/input/selection").asText(null);
            var first = chunks.get(run.at("/evidence/0/sourceId").asLong());
            var scope = new ResolvedScope(1, level, first.path("book_id").asLong(), first.path("title").asText(),
                    spine, true, end, quote == null ? null : new SelectionAnchor(quote, null, null, null),
                    null, ZoneOffset.UTC, UUID.randomUUID(), false, null, chars == null || chars.isNull() ? null : chars.asInt());
            var registry = new EvidenceRegistry();
            var previous = new HashSet<Long>();
            for (var e : run.required("evidence")) {
                long key = e.required("sourceId").asLong();
                var row = chunks.get(key);
                int index = row.required("chunk_index").asInt();
                assertTrue(e.required("allowed").asBoolean() && row.required("book_id").asLong() == scope.bookId()
                        && row.required("spine").asInt() == e.required("spine").asInt()
                        && index <= end && row.path("spine").asInt() <= spine, id);
                String text = row.required("content").asText();
                if (index == end && scope.visibleChars() != null) text = text.substring(0, scope.visibleChars());
                if (e.required("hydrated").asBoolean()) previous.add(key);
                registry.registerPassage(key, scope.bookId(), scope.bookTitle(), row.path("chapter_title").asText(),
                        text, row.path("spine").asInt(), index, "BODY");
            }
            var history = new ArrayList<HistoryMessage>();
            if (run.path("historySize").asInt() > 0) {
                for (var turn : input.at("/setup/history")) {
                    history.add(new HistoryMessage("USER", turn.path("question").asText()));
                    history.add(new HistoryMessage("ASSISTANT", turn.path("answer").asText()));
                }
            }
            var result = assembler.assemble(scope, input.at("/input/question").asText(), input.at("/input/hint").asText(null),
                    history, registry, null, null, List.of());
            int remaining = level == ScopeLevel.SELECTION ? GranularContextAssembler.BUDGET_SELECTION
                    : GranularContextAssembler.BUDGET_CHAPTER_OR_READ;
            var control = new HashSet<Long>();
            // Previous progressive/selection policy, with the same raw passages and no digest in either arm.
            for (var entry : registry.allRegistered().stream().sorted(java.util.Comparator.comparingInt(
                    EvidenceRegistry.RegisteredEvidence::chunkIndex)).toList()) {
                var item = entry.item();
                int cost = estimator.estimate("[" + item.label() + "] " + item.bookTitle() + " "
                        + item.chapterTitle() + " " + item.text());
                assertTrue(cost <= remaining || !control.isEmpty());
                if (cost <= remaining) {
                    remaining -= cost;
                    control.add(item.chunkId());
                }
            }
            // Only score after selection. Gold refs never participate in ranking.
            var gold = new HashSet<String>();
            input.at("/expect/evidence").forEach(ref -> gold.add(ref.asText()));
            java.util.function.Predicate<Long> match = key -> gold.contains(scope.bookId() + ":" + chunks.get(key).path("chunk_index").asInt());
            boolean before = control.stream().anyMatch(match);
            boolean after = result.hydratedEvidence().stream().anyMatch(item -> match.test(item.chunkId()));
            var stats = totals.computeIfAbsent(id.split("-")[0], k -> new Stats());
            stats.cases++;
            if (registry.allEvidence().stream().anyMatch(e -> match.test(e.chunkId()))) stats.registered++;
            if (previous.stream().anyMatch(match)) stats.before++;
            if (before) stats.control++;
            if (after) stats.after++;
            if (!before && after) stats.improved++;
            if (before && !after) {
                stats.regressed++;
                System.out.println("Regression: " + id);
            }
        }
        totals.forEach((family,s) -> System.out.printf(
                "%s cases=%d registered=%d historical=%d control=%d replay=%d gained=%d lost=%d%n",
                family, s.cases,s.registered,s.before,s.control,s.after,s.improved,s.regressed));
    }

    private Map<Long,JsonNode> load(java.util.Set<Long> ids) throws Exception {
        var sql = """
                SELECT json_build_object('id',c.id,'book_id',c.book_id,'title',b.title,'chapter_title',c.chapter_title,
                    'spine',c.anchor_json ->> 'spineIndex','chunk_index',c.chunk_index,'content',c.content)
                FROM book_chunks c JOIN users u ON u.id=c.user_id JOIN books b ON b.id=c.book_id AND b.user_id=u.id
                WHERE u.username='eval_reader' AND c.section_role='BODY' AND c.id IN (%s)
                """.formatted(ids.stream().map(String::valueOf).collect(Collectors.joining(",")));
        var process = new ProcessBuilder("docker","exec","-u","postgres","readin-eval-dev-postgres-1","psql",
                "-U","eval_owner","-d","readin_eval_dev","-Atc",sql).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        var rows = new HashMap<Long,JsonNode>();
        try (var reader = process.inputReader(StandardCharsets.UTF_8)) {
            for (String line; (line = reader.readLine()) != null; ) {
                var row = json.readTree(line);
                rows.put(row.required("id").asLong(),row);
            }
        }
        assertTrue(process.waitFor() == 0 && rows.keySet().equals(ids));
        return rows;
    }
}
