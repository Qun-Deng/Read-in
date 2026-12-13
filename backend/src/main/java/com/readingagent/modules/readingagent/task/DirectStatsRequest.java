package com.readingagent.modules.readingagent.task;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Optional;
import java.util.regex.Pattern;

public record DirectStatsRequest(Period period, Metric metric) {
    public enum Metric { DURATION, SESSIONS, ACTIVE_DAYS, BOOKS }

    public enum Period {
        TODAY("今天"), YESTERDAY("昨天"), WEEK("本周"), MONTH("本月"),
        LAST_7("近7天"), LAST_30("近30天"), TOTAL("累计");

        public final String label;

        Period(String label) {
            this.label = label;
        }

        public LocalDate start(LocalDate today) {
            return switch (this) {
                case TODAY -> today;
                case YESTERDAY -> today.minusDays(1);
                case WEEK -> today.with(DayOfWeek.MONDAY);
                case MONTH -> today.withDayOfMonth(1);
                case LAST_7 -> today.minusDays(6);
                case LAST_30 -> today.minusDays(29);
                case TOTAL -> null;
            };
        }
    }

    // Match the entire question: never answer just one clause of a comparison or a plan.
    private static final Pattern QUESTION = Pattern.compile(
            "(?:请问)?(?:我的?)?(今天|今日|当天|昨天|昨日|这周|本周|这一周|这个月|本月|这一月|"
            + "最?近(?:7天|七天|一周|30天|三十天|一月)|一共|总共|累计|总计|历史|全部)"
            + "(?:我的?|的)?(?:一共|总共|累计|总计)?的?(?:阅读活跃|阅读|读|看|活跃)"
            + "(?:了)?(总?时长|时间|次数|记录数|天数|书籍数|多久|多长时间|(?:多少|几)(?:分钟|个?小时|秒|次|天|本书?))"
            + "(?:是多少|有多少|有多久|为多少)?[？?。]?");
    private static final Pattern ACTIVE = Pattern.compile("活跃(?:了)?(?:天数|几天|多少天)");

    public static Optional<DirectStatsRequest> parse(String question) {
        if (question == null || question.length() > 60) return Optional.empty();
        String compact = question.replaceAll("\\s+", "");
        var matcher = QUESTION.matcher(compact);
        if (!matcher.matches() || (compact.contains("活跃") && !ACTIVE.matcher(compact).find())) {
            return Optional.empty();
        }
        Period period = switch (matcher.group(1)) {
            case "今天", "今日", "当天" -> Period.TODAY;
            case "昨天", "昨日" -> Period.YESTERDAY;
            case "这周", "本周", "这一周" -> Period.WEEK;
            case "这个月", "本月", "这一月" -> Period.MONTH;
            case "近7天", "最近7天", "近七天", "最近七天", "近一周", "最近一周" -> Period.LAST_7;
            case "近30天", "最近30天", "近三十天", "最近三十天", "近一月", "最近一月" -> Period.LAST_30;
            default -> Period.TOTAL;
        };
        Metric metric = switch (matcher.group(2)) {
            case "次数", "记录数", "几次", "多少次" -> Metric.SESSIONS;
            case "天数", "几天", "多少天" -> Metric.ACTIVE_DAYS;
            case "书籍数", "几本", "多少本", "几本书", "多少本书" -> Metric.BOOKS;
            default -> Metric.DURATION;
        };
        return Optional.of(new DirectStatsRequest(period, metric));
    }
}
