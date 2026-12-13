package com.readingagent.modules.readingagent.engine;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.reading.model.vo.DailyReadingVO;
import com.readingagent.modules.reading.model.vo.ReadingStatsVO;
import com.readingagent.modules.reading.service.ReadingService;
import com.readingagent.modules.readingagent.task.DirectStatsRequest;
import com.readingagent.modules.readingagent.task.DirectStatsRequest.Period;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Zero-LLM direct renderer for pure reading-duration and session-count questions.
 * Uses the reader's resolved IANA time zone and {@link ReadingService} directly.
 */
@Component
public class DirectReadingStats {
    private final ReadingService readingService;
    private final Clock clock;

    @Autowired
    public DirectReadingStats(Optional<ReadingService> readingService) {
        this(readingService == null ? null : readingService.orElse(null), Clock.systemUTC());
    }

    DirectReadingStats(ReadingService readingService, Clock clock) {
        this.readingService = readingService;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public boolean isAvailable() {
        return readingService != null;
    }

    public String answer(RunState run, String question) {
        DirectStatsRequest request = DirectStatsRequest.parse(question).orElseThrow();
        run.budget.reserveTools(1);
        run.toolCalls++;
        long startedAt = System.nanoTime();
        ZoneId zone = run.scope.zoneId();

        String reply = UserContext.callAs(run.scope.userId(), () -> render(request.period(), zone));
        long elapsedMs = Math.max(0L, (System.nanoTime() - startedAt) / 1_000_000L);
        run.step("tool:get_reading_state", "直查阅读统计（" + periodLabel(request.period()) + "）", elapsedMs);
        return reply;
    }

    private String render(Period period, ZoneId zone) {
        ReadingStatsVO stats = readingService.getStats(zone);
        long todaySec = stats == null || stats.todaySeconds() == null ? 0L : Math.max(0L, stats.todaySeconds());
        long totalSec = stats == null || stats.totalSeconds() == null ? 0L : Math.max(0L, stats.totalSeconds());
        long totalSessions = stats == null || stats.totalSessions() == null ? 0L : Math.max(0L, stats.totalSessions());
        LocalDate today = LocalDate.now(clock.withZone(zone));

        return switch (period) {
            case TODAY -> todaySec == 0
                    ? "今天（%s）暂无阅读记录。你累计已阅读 %s（共 %d 次记录）。"
                            .formatted(zone.getId(), formatDuration(totalSec), totalSessions)
                    : "今天（%s）共阅读 **%s**。累计已阅读 %s（共 %d 次记录）。"
                            .formatted(zone.getId(), formatDuration(todaySec), formatDuration(totalSec), totalSessions);
            case WEEK -> {
                LocalDate weekStart = today.with(DayOfWeek.MONDAY);
                List<DailyReadingVO> days = readingService.getHeatmap(14, zone);
                long weekSec = sumSince(days, weekStart, today);
                long activeDays = countActiveDays(days, weekStart, today);
                yield weekSec == 0
                        ? "本周（%s 起，%s）暂无阅读记录。今日阅读 %s。"
                                .formatted(weekStart, zone.getId(), formatDuration(todaySec))
                        : "本周（%s 至今，%s）共阅读 **%s**（活跃 %d 天），其中今日阅读 %s。"
                                .formatted(weekStart, zone.getId(), formatDuration(weekSec), activeDays, formatDuration(todaySec));
            }
            case MONTH -> {
                LocalDate monthStart = today.withDayOfMonth(1);
                List<DailyReadingVO> days = readingService.getHeatmap(35, zone);
                long monthSec = sumSince(days, monthStart, today);
                long activeDays = countActiveDays(days, monthStart, today);
                yield monthSec == 0
                        ? "本月（%s 起，%s）暂无阅读记录。累计已阅读 %s。"
                                .formatted(monthStart, zone.getId(), formatDuration(totalSec))
                        : "本月（%s 至今，%s）共阅读 **%s**（活跃 %d 天），其中今日阅读 %s。"
                                .formatted(monthStart, zone.getId(), formatDuration(monthSec), activeDays, formatDuration(todaySec));
            }
            case TOTAL -> totalSec == 0
                    ? "目前暂无阅读时长记录。"
                    : "你累计共阅读 **%s**（共 %d 次阅读记录），其中今日阅读 %s。"
                            .formatted(formatDuration(totalSec), totalSessions, formatDuration(todaySec));
        };
    }

    private static long sumSince(List<DailyReadingVO> days, LocalDate startInclusive, LocalDate endInclusive) {
        if (days == null || days.isEmpty()) {
            return 0L;
        }
        long sum = 0L;
        for (DailyReadingVO day : days) {
            if (day != null && day.date() != null
                    && !day.date().isBefore(startInclusive)
                    && !day.date().isAfter(endInclusive)
                    && day.totalSeconds() != null && day.totalSeconds() > 0) {
                sum += day.totalSeconds();
            }
        }
        return sum;
    }

    private static long countActiveDays(List<DailyReadingVO> days, LocalDate startInclusive, LocalDate endInclusive) {
        if (days == null || days.isEmpty()) {
            return 0L;
        }
        long count = 0L;
        for (DailyReadingVO day : days) {
            if (day != null && day.date() != null
                    && !day.date().isBefore(startInclusive)
                    && !day.date().isAfter(endInclusive)
                    && day.totalSeconds() != null && day.totalSeconds() > 0) {
                count++;
            }
        }
        return count;
    }

    static String formatDuration(long seconds) {
        if (seconds <= 0) {
            return "0 分钟";
        }
        if (seconds < 60) {
            return seconds + " 秒";
        }
        long totalMinutes = Math.round(seconds / 60.0);
        long hours = totalMinutes / 60;
        long minutes = totalMinutes % 60;
        if (hours == 0) {
            return minutes + " 分钟";
        }
        if (minutes == 0) {
            return hours + " 小时";
        }
        return hours + " 小时 " + minutes + " 分钟";
    }

    private static String periodLabel(Period period) {
        return switch (period) {
            case TODAY -> "今日";
            case WEEK -> "本周";
            case MONTH -> "本月";
            case TOTAL -> "累计";
        };
    }
}
