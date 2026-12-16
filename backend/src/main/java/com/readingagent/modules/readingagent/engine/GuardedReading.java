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
            防剧透事实核对：历史只用于理解指代，不可用作证据。先核对问题主体、事件顺序和说话者，再逐项检查已读原文。
            不得把事前猜测当作事后转述，不可将甲的原话归于乙，也不要用同名人物在无关场景中的身份补答。
            只输出一个 JSON 对象，不加代码围栏。格式：
            {"status":"SUPPORTED","items":[{"id":"C1:S2","subject":"主体","event":"动作或判断","kind":"FACT","answer":"短答"}]}
            event 是所选句里直接回答问题的一段连续文字，保留否定，不能写成概括。subject 只摘该句明确出现的主体；
            主体在前一句、仅能推断或无法逐字摘取时，subject 留空，不要补全人名。找不到精确短答可以只给原句编号和 kind、event。
            kind 区分叙述事实 FACT、人物说法 REPORT、猜测或条件 GUESS。说法不能独立证实事实，事前推测不能证实事后结果。
            逐一核对每个子问，分项选句。若问比喻的局限，应选择指出差异的句子而非仅介绍比喻的句子。
            id 必须是本轮 sentences 中的句子编号，不能使用历史编号。系统会从该句恢复完整依据，不必复述原文。
            最多三项。直接回答问题的短语必须在该句原文里。勿为凑数选择仅提到人名的无关句。用户只要提示时，不选暴露结果的句子。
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
        if (com.readingagent.modules.readingagent.task.TaskRouter.asksForEditionText(q)) return FACT;
        if (scope.allowExternalKnowledge() && EXTERNAL.matcher(q).find()) return BACKGROUND;
        if (q.matches("(?s).*(?:叫什么|是什么|比作什么|哪位|哪个|何人|多少|哪里人)[？?。]?$")) return FACT;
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
        return verified(tokens, visible, null, "");
    }

    static Flux<String> verified(Flux<String> tokens, List<EvidenceItem> visible, RunState run, String question) {
        return tokens.collect(StringBuilder::new, (out, part) -> {
            if (out.length() < 8193) out.append(part, 0, Math.min(part.length(), 8193 - out.length()));
        }).filter(out -> !out.isEmpty()).publishOn(reactor.core.scheduler.Schedulers.boundedElastic()).map(out -> {
            long start = System.nanoTime();
            var result = out.length() > 8192
                    ? new FactAnswer.Result(FactAnswer.Status.INSUFFICIENT, INSUFFICIENT, FactAnswer.Reason.INVALID_OUTPUT)
                    : FactAnswer.verify(out.toString(), visible, question);
            if (run != null) {
                run.budget.checkActive();
                run.step("fact:" + result.reason(), result.status().name(), (System.nanoTime()-start)/1_000_000);
            }
            return result.text();
        }).flux();
    }
}
