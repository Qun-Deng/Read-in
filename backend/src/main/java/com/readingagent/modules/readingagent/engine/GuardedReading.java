package com.readingagent.modules.readingagent.engine;

import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.readingagent.context.PassageRelevance;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;
import reactor.core.publisher.Flux;

/** A routing hint can narrow the work, never authorize a new source. */
enum GuardedReading {
    OPEN, SOCIAL, PERSONAL, BACKGROUND, INTERPRET, FACT;

    static final String INSUFFICIENT = "当前选段或已读原文还不能确认这个问题。可以选中相关段落再问我。";
    static final String EXTRACT = """
            这是防剧透的事实核对。只挑选能直接回答问题的已读原文，不使用常识、笔记、历史回答或工具摘要。
            每行必须是逐字连续短引文（4至240字）和对应标签，例如：管理员打开了房门。[C1]
            不添加解释、外层引号或小标题，最多三行。缺乏直接依据只输出 UNKNOWN。
            复合问题若只能回答一部分，先列有依据的引文，最后另起一行 UNKNOWN。
            """;
    private static final Pattern RISK = Pattern.compile(
            "结局|后文|后续|后来|最后|命运|接下来|下一|剧透|暗示|揭晓|凶手|是谁|姓什么|叫什么|死了|嫁给|娶了|下场|会不会|未读");
    private static final Pattern PERSONAL_QUERY = Pattern.compile("笔记|划线|画线|批注|札记|图谱|读后感|刚才聊|上次聊|之前聊|对话记录");
    private static final Pattern SYNTHESIS = Pattern.compile("解释|理解|含义|思考题|出题|回顾|总结|概括|梳理|分析|比喻|论证|为什么|为何|怎么理解");
    private static final Pattern EXTERNAL = Pattern.compile("时代背景|历史背景|背景知识|作者生平|作者简介|历史语境|概念渊源");
    private static final Pattern LINE = Pattern.compile("(.{4,242}?)\\s*\\[(C[1-9][0-9]*)][。.]?$");

    static GuardedReading plan(ResolvedScope scope, ReadingAgentRequest request) {
        if (!scope.isBookLocked() || !scope.spoilerGuard()) return OPEN;
        String q = request.question().strip();
        if (q.matches("(你好|谢谢你?|明白了|好的|早安|晚安)[！!。]?")) return SOCIAL;
        if (RISK.matcher(q).find()) return FACT;
        if (PERSONAL_QUERY.matcher(q).find() || "DRAFT_REFLECTION".equals(request.intentHint())) return PERSONAL;
        if (scope.allowExternalKnowledge() && EXTERNAL.matcher(q).find()) return BACKGROUND;
        return SYNTHESIS.matcher(q).find() ? INTERPRET : FACT;
    }

    boolean prefetch(ResolvedScope scope, String question, boolean hasHistory) {
        return this == FACT && !hasHistory && scope.level() == ScopeLevel.READ_SO_FAR
                && !scope.hasNoVerifiedText() && scope.selection() == null && scope.graphAnchor() == null
                && question.matches("(?s).*(什么|在哪|是谁|谁把|哪位|哪种|多少|何时|何处|几时|是否|叫什么).*")
                && question.length() <= 80 && !question.matches("(?s).*(首次|第一次|最早|上次|对比|比较|分别).*");
    }

    // Signal to stop searching, not a license to assert a fact. Quotes still require full verification.
    boolean enoughToRead(String question, List<EvidenceItem> evidence) {
        if (this != FACT || question.matches("(?s).*(又|以及|分别|再说|同时|对比|比较|和.*关系).*")) return false;
        var rank = new PassageRelevance(question);
        return evidence.stream().anyMatch(e -> e.type() == EvidenceType.PASSAGE && rank.score(e.text()) >= 2);
    }

    /** Nothing from an unverified token (including split citations) may reach SSE or replay storage. */
    static Flux<String> verified(Flux<String> tokens, List<EvidenceItem> visible) {
        return tokens.collect(StringBuilder::new, (out, part) -> {
            if (out.length() < 2048) out.append(part, 0, Math.min(part.length(), 2048 - out.length()));
        }).filter(out -> !out.isEmpty()).map(out -> {
            var quotes = new LinkedHashSet<String>();
            boolean incomplete = false;
            for (String line : out.toString().strip().split("\\R")) {
                if (line.isBlank()) continue;
                var match = LINE.matcher(line.strip());
                if (!match.matches()) {
                    incomplete = true;
                    continue;
                }
                String value = match.group(1).strip();
                if (value.startsWith("“") && value.endsWith("”")) value = value.substring(1, value.length() - 1);
                String quote = value.strip();
                String label = match.group(2);
                if (quote.length() < 4 || quote.length() > 240 || quote.contains("[") || quote.contains("]")
                        || visible.stream().noneMatch(item -> item.type() == EvidenceType.PASSAGE
                        && label.equals(item.label()) && item.text().contains(quote))) {
                    incomplete = true;
                } else if (quotes.size() < 3) {
                    quotes.add("“" + quote + "” [" + label + "]");
                }
            }
            if (quotes.isEmpty()) return INSUFFICIENT;
            return "已读原文中可以确认：\n\n" + String.join("\n\n", quotes)
                    + (incomplete ? "\n\n其余部分在当前范围内还不能确认。" : "");
        }).flux();
    }
}
