package com.readingagent.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Aggregates per-question retrieval results into the committed report (numbers only, no book text). */
record RetrievalReport(String label, String embeddingModel, String pipelineVersion,
                       List<BookStats> books, List<QuestionResult> questions) {

    record BookStats(String book, int chunks, int chars) {
    }

    /**
     * firstHitK: the smallest k (1..10 matches requested) whose results contain any gold quote; 0 if none.
     * contextCharsAt5: characters handed to the model at k=5, including neighbouring chunks.
     */
    record QuestionResult(String id, String type, String scope, int goldCount, int firstHitK,
                          double recallAt5, double recallAt10, boolean bounded, int forbiddenCount,
                          boolean leakAt5, boolean leakAt10, int contextCharsAt5, long microsAt5) {
        boolean answerable() {
            return goldCount > 0;
        }
    }

    record Metrics(int questions, double hitAt1, double hitAt3, double hitAt5, double hitAt10,
                   double recallAt5, double recallAt10, double mrrAt10, double avgContextCharsAt5) {
        static Metrics of(List<QuestionResult> results) {
            int n = results.size();
            if (n == 0) {
                return new Metrics(0, 0, 0, 0, 0, 0, 0, 0, 0);
            }
            return new Metrics(n, hit(results, 1), hit(results, 3), hit(results, 5), hit(results, 10),
                    average(results, QuestionResult::recallAt5), average(results, QuestionResult::recallAt10),
                    results.stream().mapToDouble(r -> r.firstHitK() == 0 ? 0 : 1.0 / r.firstHitK()).sum() / n,
                    results.stream().mapToInt(QuestionResult::contextCharsAt5).average().orElse(0));
        }

        private static double hit(List<QuestionResult> results, int k) {
            return (double) results.stream().filter(r -> r.firstHitK() > 0 && r.firstHitK() <= k).count()
                    / results.size();
        }

        private static double average(List<QuestionResult> results,
                                      java.util.function.ToDoubleFunction<QuestionResult> metric) {
            return results.stream().mapToDouble(metric).average().orElse(0);
        }
    }

    record Leakage(int questions, double leakRateAt5, double leakRateAt10) {
    }

    Map<String, Metrics> metricsByGroup() {
        Map<String, Metrics> groups = new LinkedHashMap<>();
        List<QuestionResult> answerable = questions.stream()
                .filter(QuestionResult::answerable).filter(r -> !"spoiler".equals(r.type())).toList();
        groups.put("overall", Metrics.of(answerable));
        groups.put("scope: book", Metrics.of(filter(answerable, r -> "book".equals(r.scope()))));
        groups.put("scope: library", Metrics.of(filter(answerable, r -> "library".equals(r.scope()))));
        answerable.stream().map(QuestionResult::type).distinct().sorted()
                .forEach(type -> groups.put("type: " + type, Metrics.of(filter(answerable, r -> type.equals(r.type())))));
        return groups;
    }

    /** Over questions that name passages past the reader's position. */
    Leakage leakage() {
        List<QuestionResult> checked = filter(questions, r -> r.bounded() && r.forbiddenCount() > 0);
        return new Leakage(checked.size(), rate(checked, QuestionResult::leakAt5), rate(checked, QuestionResult::leakAt10));
    }

    String markdown() {
        StringBuilder md = new StringBuilder();
        md.append("# Retrieval evaluation: ").append(label).append("\n\n");
        md.append("- Date: ").append(LocalDate.now()).append('\n');
        md.append("- Embedding model: `").append(embeddingModel).append("`\n");
        md.append("- Pipeline version: `").append(pipelineVersion).append("`\n");
        md.append("- Questions: ").append(questions.size()).append("\n\n");
        md.append("| Group | n | Hit@1 | Hit@3 | Hit@5 | Hit@10 | Recall@5 | Recall@10 | MRR@10 | Context chars@5 |\n");
        md.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        metricsByGroup().forEach((group, m) -> md.append(String.format(Locale.ROOT,
                "| %s | %d | %s | %s | %s | %s | %s | %s | %.3f | %.0f |%n", group, m.questions(),
                pct(m.hitAt1()), pct(m.hitAt3()), pct(m.hitAt5()), pct(m.hitAt10()),
                pct(m.recallAt5()), pct(m.recallAt10()), m.mrrAt10(), m.avgContextCharsAt5())));
        Leakage leakage = leakage();
        md.append("\n## Reading boundary\n\n");
        md.append(String.format(Locale.ROOT,
                "%d questions ask about passages past the reader's position. Leak rate (such a passage is returned): "
                        + "%s at k=5, %s at k=10.%n", leakage.questions(),
                pct(leakage.leakRateAt5()), pct(leakage.leakRateAt10())));
        md.append("\n| Question | Leaks at k=5 | Leaks at k=10 |\n|---|---|---|\n");
        questions.stream().filter(r -> r.bounded() && r.forbiddenCount() > 0).forEach(r -> md.append("| ").append(r.id())
                .append(" | ").append(r.leakAt5() ? "yes" : "no").append(" | ")
                .append(r.leakAt10() ? "yes" : "no").append(" |\n"));
        md.append("\n## Corpus\n\n| Book | Chunks | Characters |\n|---|---:|---:|\n");
        books.forEach(b -> md.append("| ").append(b.book()).append(" | ").append(b.chunks()).append(" | ")
                .append(b.chars()).append(" |\n"));
        md.append("\nWhole-book alternative: the largest book is ")
                .append(books.stream().mapToInt(BookStats::chars).max().orElse(0))
                .append(" characters of chunk text, against an average of ")
                .append(String.format(Locale.ROOT, "%.0f", metricsByGroup().get("overall").avgContextCharsAt5()))
                .append(" retrieved at k=5.\n");
        md.append("\n## Misses at k=10\n\n");
        String misses = questions.stream().filter(QuestionResult::answerable).filter(r -> r.firstHitK() == 0)
                .map(QuestionResult::id).collect(Collectors.joining(", "));
        md.append(misses.isEmpty() ? "None." : misses).append('\n');
        return md.toString();
    }

    Path write(Path directory) throws IOException {
        Files.createDirectories(directory);
        String name = "retrieval-" + label.replaceAll("[^A-Za-z0-9._-]", "-");
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("label", label);
        json.put("date", LocalDate.now().toString());
        json.put("embeddingModel", embeddingModel);
        json.put("pipelineVersion", pipelineVersion);
        json.put("metrics", metricsByGroup());
        json.put("leakage", leakage());
        json.put("books", books);
        json.put("questions", questions);
        new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT)
                .writeValue(directory.resolve(name + ".json").toFile(), json);
        Path markdown = directory.resolve(name + ".md");
        Files.writeString(markdown, markdown());
        return markdown;
    }

    private static <T> List<T> filter(List<T> items, Predicate<T> predicate) {
        return new ArrayList<>(items.stream().filter(predicate).toList());
    }

    private static double rate(List<QuestionResult> results, Predicate<QuestionResult> leaked) {
        return results.isEmpty() ? 0 : (double) results.stream().filter(leaked).count() / results.size();
    }

    private static String pct(double value) {
        return String.format(Locale.ROOT, "%.1f%%", value * 100);
    }
}
