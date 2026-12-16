package com.readingagent.modules.readingagent.engine;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.regex.Pattern;

/** Negative checks only: a source match is not proof of semantic entailment. */
record ClaimEvidence(String subject, String event, Kind kind) {
    enum Kind { FACT, REPORT, GUESS, UNKNOWN }
    static final ClaimEvidence LEGACY = new ClaimEvidence("", "", Kind.UNKNOWN);
    private static final Pattern SPECULATION = Pattern.compile(
            "猜想|猜测|猜是|猜的|也许|恐怕|估计|或许|可能是|应该是|我想是|大概|想必|说不定|似乎|推测|怀疑");
    private static final Pattern CONDITION = Pattern.compile("如果|假如|若是|假定|倘若|一旦");
    private static final Pattern REPORT = Pattern.compile("据说|听说|传闻|听人说|据称|自称|声称|转述");
    private static final Pattern DIRECT = Pattern.compile("证实|确实|确认|查明|确定|证明|实际|究竟|到底|真相|亲眼|事实");
    private static final Pattern HYPOTHESIS = Pattern.compile("猜|推测|假设|怀疑|可能|认为|以为|推断|想法|如何看");
    private static final Pattern INTRO = Pattern.compile("介绍给|介绍了谁|引见");
    private static final Pattern LIMIT = Pattern.compile("局限|不贴切|不合适|不恰当|缺陷|不足之处");
    private static final Pattern CONTRAST = Pattern.compile("不太?[合恰能同适对够妥]|并非|无法|局限|缺点|缺陷|不足|不贴切|有问题|不同之处");

    static ClaimEvidence from(JsonNode item) {
        if (!item.has("kind") && !item.has("subject") && !item.has("event")) return LEGACY;
        return new ClaimEvidence(item.path("subject").asText("").strip(), item.path("event").asText("").strip(),
                Kind.valueOf(item.path("kind").asText()));
    }

    boolean supports(String question, String sentence, boolean afterEvent) {
        if (this != LEGACY && (kind == Kind.UNKNOWN || event.isBlank() || event.length() > 64
                || subject.length() > 40 || !sentence.contains(event) || !sentence.contains(subject))) return false;
        if (INTRO.matcher(question).find() && !sentence.matches("(?s).*(介绍|引见|认识一下|引荐).*")) return false;
        if (LIMIT.matcher(question).find() && !CONTRAST.matcher(sentence).find()) return false;
        if (CONDITION.matcher(sentence).find() && !CONDITION.matcher(question).find()) return false;
        if (speculative(sentence) && (afterEvent || !HYPOTHESIS.matcher(question).find())) return false;
        return !DIRECT.matcher(question).find() || kind != Kind.REPORT && !REPORT.matcher(sentence).find();
    }

    boolean speculative(String text) {
        return SPECULATION.matcher(text).find() || kind == Kind.GUESS && !CONDITION.matcher(text).find();
    }

    boolean indirect(String text) {
        return speculative(text) || kind == Kind.REPORT || REPORT.matcher(text).find() || CONDITION.matcher(text).find();
    }
}
