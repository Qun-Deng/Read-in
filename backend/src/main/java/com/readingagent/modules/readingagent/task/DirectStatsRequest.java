package com.readingagent.modules.readingagent.task;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * High-precision parser for pure reading duration / session-count questions in LIBRARY scope.
 * Advisory, plan, book-content, note, or comparison questions are explicitly rejected so they stay
 * on the LLM path and never get mistaken for a raw number lookup.
 */
public record DirectStatsRequest(Period period) {

    public enum Period {
        TODAY,
        WEEK,
        MONTH,
        TOTAL
    }

    private static final List<String> DISQUALIFIERS = List.of(
            "合适", "建议", "应该", "怎么", "如何", "为什么", "为何", "计划", "重排", "调整", "目标", "推荐",
            "什么书", "哪本", "哪几本", "书名", "哪些书", "笔记", "划线", "画线", "批注", "札记",
            "总结", "回顾", "复盘", "内容", "情节", "主题", "观点", "比较", "对比", "《", "》",
            "图谱", "记忆", "出题", "考考", "帮我", "安排");

    private static final Pattern METRIC = Pattern.compile(
            "(?:读了|看了|阅读(?:了|时长|时间|记录|次数)?)(?:多少|几(?:分钟|小时|个小时|次|天)|多久|多长时间)"
                    + "|(?:阅读(?:时长|时间|总时长|次数)|总阅读(?:时长|时间))(?:是多少|有多少|有多久|为多少)?");

    private static final Pattern TODAY = Pattern.compile("今天|今日|当天");
    private static final Pattern WEEK = Pattern.compile("这周|本周|这一周|最近(?:7|七)天|近(?:7|七)天|近一周|最近一周");
    private static final Pattern MONTH = Pattern.compile("这个月|本月|这一月|最近(?:30|三十)天|近(?:30|三十)天|近一月|最近一月");
    private static final Pattern TOTAL = Pattern.compile("一共|总共|累计|总计|历史|全部");

    public static Optional<DirectStatsRequest> parse(String rawQuestion) {
        if (rawQuestion == null) {
            return Optional.empty();
        }
        String question = rawQuestion.strip().replaceAll("\\s+", "");
        if (question.isEmpty() || question.length() > 40) {
            return Optional.empty();
        }
        for (String banned : DISQUALIFIERS) {
            if (question.contains(banned)) {
                return Optional.empty();
            }
        }
        if (!METRIC.matcher(question).find()) {
            return Optional.empty();
        }
        boolean hasToday = TODAY.matcher(question).find();
        boolean hasWeek = WEEK.matcher(question).find();
        boolean hasMonth = MONTH.matcher(question).find();
        boolean hasTotal = TOTAL.matcher(question).find();

        int matchedPeriods = (hasToday ? 1 : 0) + (hasWeek ? 1 : 0) + (hasMonth ? 1 : 0);
        if (matchedPeriods > 1) {
            return Optional.empty();
        }
        if (hasToday) {
            return Optional.of(new DirectStatsRequest(Period.TODAY));
        }
        if (hasWeek) {
            return Optional.of(new DirectStatsRequest(Period.WEEK));
        }
        if (hasMonth) {
            return Optional.of(new DirectStatsRequest(Period.MONTH));
        }
        if (hasTotal) {
            return Optional.of(new DirectStatsRequest(Period.TOTAL));
        }
        return Optional.empty();
    }
}
