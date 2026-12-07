package com.readingagent.modules.plan.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.plan.persistence.PlanToolMapper;
import java.time.LocalDate;
import org.springframework.stereotype.Component;

@Component
public class PlanReadingBehaviorTool
        implements ReadOnlyAgentTool<PlanReadingBehaviorTool.Query, PlanReadingBehaviorTool.Snapshot> {

    private final PlanToolMapper mapper;

    public PlanReadingBehaviorTool(PlanToolMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Snapshot execute(Query input) {
        Long userId = currentUserId();
        LocalDate startDate = input.asOfDate().minusDays(input.windowDays() - 1L);
        PlanToolMapper.BehaviorTotalsRow totals = mapper.behaviorTotals(
                userId, startDate, input.asOfDate());
        PlanToolMapper.PreferredHourRow preferred = mapper.preferredHour(
                userId, startDate, input.asOfDate());

        long sessions = valueOrZero(totals == null ? null : totals.totalSessions());
        int activeDays = totals == null || totals.activeDays() == null ? 0 : totals.activeDays();
        long totalSeconds = valueOrZero(totals == null ? null : totals.totalSeconds());
        long averageSessionSeconds = totals == null || totals.averageSessionSeconds() == null
                ? 0 : Math.round(totals.averageSessionSeconds());
        long averageActiveDaySeconds = activeDays == 0 ? 0 : Math.round((double) totalSeconds / activeDays);
        Integer preferredHour = preferred == null ? null : preferred.hour();

        return new Snapshot(
                startDate,
                input.asOfDate(),
                input.windowDays(),
                sessions,
                activeDays,
                totalSeconds,
                averageSessionSeconds,
                averageActiveDaySeconds,
                preferredHour,
                window(preferredHour));
    }

    private Window window(Integer hour) {
        if (hour == null) {
            return Window.UNKNOWN;
        }
        if (hour >= 5 && hour < 12) {
            return Window.MORNING;
        }
        if (hour < 17) {
            return Window.AFTERNOON;
        }
        if (hour < 22) {
            return Window.EVENING;
        }
        return Window.NIGHT;
    }

    private long valueOrZero(Long value) {
        return value == null ? 0 : value;
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }

    public record Query(LocalDate asOfDate, int windowDays) {
        public Query {
            if (asOfDate == null) {
                throw new IllegalArgumentException("asOfDate is required");
            }
            if (windowDays < 7 || windowDays > 28) {
                throw new IllegalArgumentException("windowDays must be between 7 and 28");
            }
        }
    }

    public record Snapshot(
            LocalDate startDate,
            LocalDate endDate,
            int windowDays,
            long totalSessions,
            int activeDays,
            long totalSeconds,
            long averageSessionSeconds,
            long averageActiveDaySeconds,
            Integer preferredHour,
            Window preferredWindow) {
    }

    public enum Window {
        MORNING,
        AFTERNOON,
        EVENING,
        NIGHT,
        UNKNOWN
    }
}
