package com.readingagent.eval;

import com.readingagent.eval.RetrievalReport.QuestionResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/** Compact experiment artifact: IDs and metrics only, never questions, passages or vectors. */
final class RetrievalComparison {
    private RetrievalComparison() {}

    static void write(Path directory, List<RetrievalReport> arms, String instruction) throws IOException {
        var first = arms.getFirst();
        var md = new StringBuilder("# 同索引检索消融\n\n")
                .append("模型：`").append(first.embeddingModel()).append("`；管线：`")
                .append(first.pipelineVersion()).append("`；查询前缀：").append(instruction).append("。\n\n");
        md.append("同一 PostgreSQL 实例、切片与查询向量。单书带同章邻块，书架不扩展。")
                .append("VECTOR 关闭词法分支，TRGM 使用 pg_trgm，PHRASE 使用原 PGroonga 查询，")
                .append("BIGRAM 对长中文词追加相邻双字词。TRGM、PHRASE、BIGRAM 均使用向量融合。")
                .append("LEXICAL 与 LEXICAL_BIGRAM 分别测试不使用向量的原查询和双字扩展。\n\n");
        md.append("| 范围 | 策略 | 题数 | Hit@1 | Hit@5 | Recall@5 | Recall@10 | MRR@10 | 字符@5 |\n")
                .append("|---|---|---:|---:|---:|---:|---:|---:|---:|\n");
        for (String group : first.metricsByGroup().keySet()) {
            for (var report : arms) {
                var m = report.metricsByGroup().get(group);
                md.append(String.format(Locale.ROOT, "| %s | %s | %d | %.1f%% | %.1f%% | %.1f%% | %.1f%% | %.3f | %.0f |%n",
                        group, report.label(), m.questions(), m.hitAt1() * 100, m.hitAt5() * 100, m.recallAt5() * 100,
                        m.recallAt10() * 100, m.mrrAt10(), m.avgContextCharsAt5()));
            }
        }
        md.append("\n## 边界和开销\n\n")
                .append("耗时按全部题 k=5 的 Mapper 查询和结果映射计算，不含向量生成、重排与回答。")
                .append("边界仅验证给定块号的检索，不代表阅读器字符级防剧透效果。\n\n")
                .append("| 策略 | 命中禁用片段@5 | @10 | P50 (ms) | P95 (ms) |\n|---|---:|---:|---:|---:|\n");
        for (var report : arms) {
            var guarded = report.questions().stream().filter(q -> q.bounded() && q.forbiddenCount() > 0).toList();
            long[] times = report.questions().stream().mapToLong(QuestionResult::microsAt5).sorted().toArray();
            md.append(String.format(Locale.ROOT, "| %s | %d/%d | %d/%d | %.2f | %.2f |%n", report.label(),
                    guarded.stream().filter(QuestionResult::leakAt5).count(), guarded.size(),
                    guarded.stream().filter(QuestionResult::leakAt10).count(), guarded.size(),
                    times[(times.length - 1) / 2] / 1000.0, times[(int) Math.ceil(times.length * .95) - 1] / 1000.0));
        }
        md.append("\n## Recall@5 变化（排除边界题）\n\n");
        for (var arm : arms) {
            String reference = arm.label().startsWith("LEXICAL") ? "LEXICAL" : "PHRASE";
            var baseline = arms.stream().filter(r -> r.label().equals(reference)).findFirst().orElseThrow();
            if (arm == baseline) continue;
            md.append("- ").append(arm.label()).append(" 相对 ").append(reference).append(" 提升：").append(changes(baseline, arm, 1))
                    .append("；退化：").append(changes(baseline, arm, -1)).append("。\n");
        }
        Files.writeString(directory.resolve("comparison.md"), md);
    }

    private static String changes(RetrievalReport base, RetrievalReport other, int sign) {
        var prior = base.questions().stream().collect(Collectors.toMap(QuestionResult::id, QuestionResult::recallAt5));
        var ids = other.questions().stream().filter(q -> !"spoiler".equals(q.type()))
                .filter(q -> sign * (q.recallAt5() - prior.get(q.id())) > 0)
                .map(QuestionResult::id).collect(Collectors.joining(", "));
        return ids.isEmpty() ? "无" : ids;
    }
}
