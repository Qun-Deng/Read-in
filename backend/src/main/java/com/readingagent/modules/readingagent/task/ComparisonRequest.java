package com.readingagent.modules.readingagent.task;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Require two explicit titles. A synthesis hint or an incidental mention alone is not a comparison. */
public record ComparisonRequest(List<Title> titles, String topic, boolean notes, boolean notesForEach) {
    public record Title(String name, String author) {}

    private static final Pattern TITLE = Pattern.compile("《([^《》\\n]{1,255})》(?:（作者：([^（）\\n]{1,120})）)?");
    private static final Pattern COMPARE = Pattern.compile(
            "比较|对照|对比|异同|不同|相同|共同|区别|差异|相似|分别|如何写|如何看待|怎样描写|有何联系|互相印证|各找一种|(?:中|里)的.{1,24}是.{1,20}还是");
    private static final Pattern OTHER = Pattern.compile(
            "联网|网络搜索|外部资料|生成札记|写一篇|保存|添加|调整计划|创建计划|只看笔记|只比较笔记|不要比较|不做对比");
    private static final Pattern PERSONAL = Pattern.compile(
            "(?:我的|我之前的|我做的|我写的|个人|结合|参考|查阅|根据)(?:我的|我之前的|个人|两本书的|各自的|读书)?(?:笔记|批注|划线|札记|摘录)");

    /** Split only explicit two-sided phrasing. A single shared concept stays shared. */
    public List<String> searchTopics(String question) {
        var matcher = TITLE.matcher(question);
        if (!matcher.find()) return List.of(topic,topic);
        int firstEnd = matcher.end();
        if (!matcher.find()) return List.of(topic,topic);
        String between = question.substring(firstEnd, matcher.start()).strip();
        String tail = question.substring(matcher.end()).strip();
        String left = between.replaceFirst("[与和及、，,]$", "").strip();
        if (!left.isEmpty() && !left.matches("^(?:中|里)?的?$")) {
            String a = focus(left), b = focus(tail);
            if (!a.isBlank() && !b.isBlank()) return List.of(a,b);
        }
        var quoted = Pattern.compile("[“「]([^”」]{1,40})[”」]").matcher(tail);
        if (quoted.find()) {
            String phrase = quoted.group(1);
            String other = tail.substring(quoted.end()).strip();
            if (other.matches("^[与和].+")) {
                String right = focus(other.substring(1));
                if (!right.isBlank()) return List.of(phrase, right);
            }
            if (tail.substring(0,quoted.start()).matches(".*(?:如何|怎样|分别).*")) return List.of(phrase, phrase);
        }
        String shared = focus(tail);
        var pair = shared.split("[与和]", -1);
        if (pair.length == 2 && focus(pair[0]).length() >= 2 && focus(pair[1]).length() >= 2) {
            return List.of(focus(pair[0]),focus(pair[1]));
        }
        if (shared.isBlank() || notes || shared.startsWith("各找")) return List.of(topic, topic);
        return List.of(shared, shared);
    }

    private static String focus(String text) {
        return text.replaceFirst("^[，,\\s]*(?:里|中)?(?:的|关于)?[，,\\s]*", "")
                .replaceFirst("(?:分别|如何|怎样|有什么|有何|有哪|[，,。？！?]).*$", "")
                .replaceAll("[“”「」]", "").strip();
    }

    public static Optional<ComparisonRequest> parse(String question) {
        var matches = TITLE.matcher(question);
        var titles = new ArrayList<Title>();
        while (matches.find()) {
            if (titles.size() == 2 || matches.group(1).isBlank()) return Optional.empty();
            titles.add(new Title(matches.group(1).strip(), matches.group(2) == null ? null : matches.group(2).strip()));
        }
        String intent = matches.replaceAll(" ").strip();
        if (titles.size() != 2 || intent.contains("《") || intent.contains("》")
                || !COMPARE.matcher(intent).find() || OTHER.matcher(intent).find()) return Optional.empty();
        boolean notes = PERSONAL.matcher(intent).find()
                && !intent.matches("(?s).*(?:不要|不必|无需|不用|不看|不结合|排除).{0,10}(?:笔记|批注|划线|札记|摘录).*");
        String topic = PERSONAL.matcher(intent).replaceAll("").replaceAll("^[请，,\\s]*", "")
                .replaceAll("^(?:比较|对照|对比)\\s*", "")
                .replaceAll("^(?:和|与|及|、)\\s*", "").replaceAll("^(?:中|里)?的", "")
                .replaceAll("[。！？?]$", "").strip();
        return Optional.of(new ComparisonRequest(List.copyOf(titles), topic.isBlank() ? "主题与写作手法" : topic,
                notes, notes && (intent.contains("分别") || intent.contains("各自") || intent.contains("每本"))));
    }
}
