package com.readingagent.modules.assistant.model;

import java.util.List;
import java.util.Locale;

/**
 * Cognitive response modes for 伴读助手. Readers may leave the mode on AUTO (default) or explicitly
 * pick a mode in the UI.
 */
public enum AssistantMode {
    AUTO("智能路由"),
    FACT_QA("事实精查"),
    IDEA_SYNTHESIS("跨书综合"),
    SOCRATIC_DIALOGUE("思辨追问"),
    PLAN_COACH("计划教练");

    private final String displayLabel;

    AssistantMode(String displayLabel) {
        this.displayLabel = displayLabel;
    }

    public String displayLabel() {
        return displayLabel;
    }

    public static AssistantMode resolve(AssistantMode requested, AssistantPlan plan, String question) {
        if (requested != null && requested != AUTO) {
            return requested;
        }
        String normalized = question == null ? "" : question.toLowerCase(Locale.ROOT);
        if (plan != null && plan.proposeReplan()) {
            return PLAN_COACH;
        }
        if (containsAny(normalized, "阅读计划", "计划", "放慢", "加快", "进度安排", "每日时长", "replan", "schedule")) {
            return PLAN_COACH;
        }
        List<AssistantPlan.ToolRequest> tools = plan == null || plan.tools() == null ? List.of() : plan.tools();
        boolean usesGraph = tools.stream()
                .anyMatch(t -> t != null && t.name() == AssistantPlan.ToolName.CONCEPT_GRAPH);
        if (usesGraph || containsAny(normalized,
                "跨书", "对比", "比较", "呼应", "联系", "主题", "脉络", "共同点", "差异", "张力", "演变",
                "compare", "contrast", "theme", "connect", "synthesis")) {
            return IDEA_SYNTHESIS;
        }
        if (containsAny(normalized,
                "为什么", "怎么理解", "如何理解", "反思", "思辨", "启发", "追问", "探讨", "意味",
                "why", "reflect", "socratic", "discuss")) {
            return SOCRATIC_DIALOGUE;
        }
        return FACT_QA;
    }

    private static boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
