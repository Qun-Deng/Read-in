package com.readingagent.modules.readingagent.engine;

import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.readingagent.context.PassageRelevance;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import java.util.List;
import java.util.regex.Pattern;
import reactor.core.publisher.Flux;

/** A routing hint can narrow the work, never authorize a new source. */
enum GuardedReading {
    OPEN, SOCIAL, PERSONAL, BACKGROUND, INTERPRET, FACT;

    static final String INSUFFICIENT = "当前选段或已读原文还不能确认这个问题。可以选中相关段落再问我。";
    static final String EXTRACT = """
            防剧透事实核对：历史只用于理解指代，不可用作证据。先核对问题主体，再逐项检查已读原文。
            只输出一个 JSON 对象，不加代码围栏。格式：
            {"status":"SUPPORTED","items":[{"label":"C1","anchor":"一段能定位答案的连续原文","answer":"答案"}]}
            每个条目必须有原文标签和一句中的连续定位词（建议6至24字），不必抄写整句。保留原字形，系统会从该条原文中恢复完整依据。
            最多三项。直接回答问题的短语必须在同句原文里。不要引用无关片段或预测后文。
            answer 只能摘录引文中直接回答问题的短语，不能漏掉否定、条件或猜测语气，不适合摘录时留空。
            全部有据用 SUPPORTED；仅部分有据用 PARTIAL 并保留可确认的部分；指代不明用 AMBIGUOUS；
            无直接依据时用 INSUFFICIENT。后两者 items 为空。禁止暗示未来，也不要用通识补齐缺项。
            """;
    private static final Pattern RISK = Pattern.compile(
            "结局|后文|后续|后来|最后|命运|接下来|下一|剧透|暗示|揭晓|凶手|是谁|姓什么|叫什么|死了|嫁给|娶了|下场|会不会|未读");
    private static final Pattern PERSONAL_QUERY = Pattern.compile("笔记|划线|画线|批注|札记|图谱|读后感|刚才聊|上次聊|之前聊|对话记录");
    private static final Pattern SYNTHESIS = Pattern.compile("解释|理解|含义|思考题|出题|^(?:帮我|请|请帮我)?回顾|总结|概括|梳理|分析|比喻|论证|为什么|为何|怎么理解");
    private static final Pattern EXTERNAL = Pattern.compile("时代背景|历史背景|背景知识|作者生平|作者简介|历史语境|概念渊源");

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
    boolean enoughToRead(String question, List<EvidenceItem> evidence, String subject) {
        if (this != FACT || question.matches("(?s).*(又|以及|分别|再说|同时|对比|比较|和.*关系).*")) return false;
        var rank = new PassageRelevance(question);
        return evidence.stream().anyMatch(e -> e.type() == EvidenceType.PASSAGE
                && (subject == null || e.text().contains(subject)) && rank.score(e.text()) >= 2);
    }

    /** Nothing from an unverified token (including split citations) may reach SSE or replay storage. */
    static Flux<String> verified(Flux<String> tokens, List<EvidenceItem> visible) {
        return tokens.collect(StringBuilder::new, (out, part) -> {
            if (out.length() < 8193) out.append(part, 0, Math.min(part.length(), 8193 - out.length()));
        }).filter(out -> !out.isEmpty()).map(out -> out.length() > 8192
                ? INSUFFICIENT : FactAnswer.verify(out.toString(), visible).text()).flux();
    }
}
