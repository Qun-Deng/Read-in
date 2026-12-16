package com.readingagent.modules.rag.rerank;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.ToIntBiFunction;
import java.util.regex.Pattern;

/** At most two independently searchable needs. Never supplies a book, position or permission. */
public record EvidencePlan(List<String> needs) {
    private static final Pattern CLAUSES = Pattern.compile("[？?；;]|[，,](?:又|再|而|以及|同时|还|并且)?|后来(?=在)");
    private static final Pattern PAIR = Pattern.compile("以及|与|和");
    private static final Pattern DIRECTIVE = Pattern.compile(
            "^(?:请)?(?:分别|各自)?(?:找出|定位|找两处|查找|说明|回答|找|再说|解释)?|(?:的原文|的地方|分别在哪里|分别写在哪里)[？?。]?$");

    public EvidencePlan {
        needs = List.copyOf(needs);
        if (needs.size() > 2) throw new IllegalArgumentException("Too many evidence needs");
    }

    public static EvidencePlan parse(String question) {
        if (question == null || question.length() > 180 || question.contains("《")) return new EvidencePlan(List.of());
        String query = question.replaceFirst("[。？?]请?(?:分别定位|找两处|分开回答|分别回答)[。？?]?$", "");
        var sentences = split(Pattern.compile("[？?；;]"),query);
        if (sentences.size()==2 && !sentences.getLast().matches("请?(?:分别)?(?:说明|定位|回答|找两处).*")) {
            return new EvidencePlan(sentences);
        }
        boolean paired = question.matches("(?s).*(?:分别|各自|两处|对照|比较|两段).*");
        if (paired) {
            String focus = query.replaceFirst("^.*[？?。；;](?=请?分别)", "");
            var pair = split(PAIR, focus);
            if (pair.size() == 2) return new EvidencePlan(pair);
        }
        var parts = split(CLAUSES, query);
        if (parts.size() == 2 && (paired || query.matches("(?s).*(?:[？?；;].+|[，,](?:又|还|再|以及|同时)|后来在).*"))) {
            return new EvidencePlan(parts);
        }
        return new EvidencePlan(List.of());
    }

    private static List<String> split(Pattern separator, String query) {
        return separator.splitAsStream(query).map(String::strip)
                .map(s -> DIRECTIVE.matcher(s).replaceAll("").strip())
                .filter(s -> s.length() >= 4 && s.length() <= 80)
                .filter(s -> !s.matches("^(?:请)?(?:只引用|不要猜|只用|不要补|不许猜|请勿|不得补|别剧透|没有依据|若无依据).*"))
                .distinct().limit(3).toList();
    }

    /** Reserve the best positive hit per need; keep the original rank for all remaining slots. */
    public <T> List<T> reserve(List<T> ranked, ToIntBiFunction<String, T> score) {
        if (needs.isEmpty() || ranked.size() < 2) return ranked;
        var ordered = new LinkedHashSet<T>();
        for (var need : needs) {
            T best = null;
            int max = 0;
            for (var item : ranked) {
                int value = score.applyAsInt(need, item);
                if (value > max) {
                    best = item;
                    max = value;
                }
            }
            if (best != null) ordered.add(best);
        }
        ordered.addAll(ranked);
        return List.copyOf(ordered);
    }
}
