package com.readingagent.modules.readingagent.engine;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.reading.service.ReadingService;
import com.readingagent.modules.readingagent.task.DirectStatsRequest;
import com.readingagent.modules.readingagent.task.DirectStatsRequest.Period;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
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

        String reply = UserContext.callAs(run.scope.userId(), () -> render(request, zone));
        long elapsedMs = Math.max(0L, (System.nanoTime() - startedAt) / 1_000_000L);
        run.step("tool:get_reading_state", "直查阅读统计（" + request.period().label + "）", elapsedMs);
        return reply;
    }

    private String render(DirectStatsRequest request, ZoneId zone) {
        LocalDate today = LocalDate.now(clock.withZone(zone));
        Period period = request.period();
        LocalDate start = period.start(today);
        LocalDate end = period == Period.YESTERDAY ? start : today;
        var totals = readingService.getTotals(start, end);
        String range = start == null ? "截至 " + end : start.equals(end) ? end.toString() : start + " 至 " + end;
        String answer = switch (request.metric()) {
            case DURATION -> "共阅读 **" + formatDuration(totals.seconds()) + "**";
            case SESSIONS -> "共有 **" + totals.sessions() + " 次**阅读记录";
            case ACTIVE_DAYS -> "有 **" + totals.activeDays() + " 天**阅读记录";
            case BOOKS -> "读过 **" + totals.books() + " 本**不同的书";
        };
        return "%s（%s，%s）%s。".formatted(period.label, range, zone.getId(), answer);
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

}
