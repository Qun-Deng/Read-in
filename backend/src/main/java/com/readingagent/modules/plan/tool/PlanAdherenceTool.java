package com.readingagent.modules.plan.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.plan.model.ReadingPlan;
import com.readingagent.modules.plan.persistence.PlanToolMapper;
import com.readingagent.modules.plan.persistence.ReadingPlanStore;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.stereotype.Component;

@Component
public class PlanAdherenceTool
        implements ReadOnlyAgentTool<PlanAdherenceTool.Query, PlanAdherenceTool.Snapshot> {

    private final ReadingPlanStore plans;
    private final PlanToolMapper mapper;

    public PlanAdherenceTool(ReadingPlanStore plans, PlanToolMapper mapper) {
        this.plans = plans;
        this.mapper = mapper;
    }

    @Override
    public Snapshot execute(Query input) {
        Long userId = currentUserId();
        ReadingPlan plan = plans.active();
        if (plan == null) {
            return Snapshot.none(input.evaluationDate());
        }
        LocalDate endDate = input.evaluationDate().minusDays(1);
        if (endDate.isAfter(plan.endDate())) {
            endDate = plan.endDate();
        }
        if (endDate.isBefore(plan.startDate())) {
            return Snapshot.empty(plan, input.evaluationDate());
        }

        List<PlanToolMapper.PlannedAdherenceRow> planned =
                mapper.plannedAdherence(userId, plan.id(), plan.startDate(), endDate);
        List<PlanToolMapper.ActualAdherenceRow> actual =
                mapper.actualAdherence(userId, plan.startDate(), endDate);
        return aggregate(plan, input.evaluationDate(), endDate, planned, actual);
    }

    private Snapshot aggregate(
            ReadingPlan plan,
            LocalDate evaluationDate,
            LocalDate metricsEndDate,
            List<PlanToolMapper.PlannedAdherenceRow> planned,
            List<PlanToolMapper.ActualAdherenceRow> actual) {
        Map<LocalDate, Long> plannedSecondsByDate = new TreeMap<>();
        Map<LocalDate, Long> actualSecondsByDate = new TreeMap<>();
        Map<Long, Long> plannedSecondsByBook = new HashMap<>();
        Map<Long, Long> actualSecondsByBook = new HashMap<>();
        Map<Long, String> bookTitles = new HashMap<>();
        Set<LocalDate> dates = new HashSet<>();
        Set<Long> bookIds = new HashSet<>();

        long totalPlannedSeconds = 0;
        for (PlanToolMapper.PlannedAdherenceRow row : planned) {
            long seconds = valueOrZero(row.plannedMinutes()) * 60;
            totalPlannedSeconds += seconds;
            plannedSecondsByDate.merge(row.date(), seconds, Long::sum);
            plannedSecondsByBook.merge(row.bookId(), seconds, Long::sum);
            dates.add(row.date());
            bookIds.add(row.bookId());
            if (row.bookTitle() != null) {
                bookTitles.put(row.bookId(), row.bookTitle());
            }
        }

        long totalActualSeconds = 0;
        for (PlanToolMapper.ActualAdherenceRow row : actual) {
            long seconds = valueOrZero(row.actualSeconds());
            totalActualSeconds += seconds;
            actualSecondsByDate.merge(row.date(), seconds, Long::sum);
            actualSecondsByBook.merge(row.bookId(), seconds, Long::sum);
            dates.add(row.date());
            bookIds.add(row.bookId());
            bookTitles.put(row.bookId(), row.bookTitle());
        }

        int plannedDays = plannedSecondsByDate.size();
        int activeActualDays = actualSecondsByDate.size();
        int missedDays = 0;
        List<DayAdherence> days = new ArrayList<>();
        for (LocalDate date : dates) {
            long plannedSeconds = plannedSecondsByDate.getOrDefault(date, 0L);
            long actualSeconds = actualSecondsByDate.getOrDefault(date, 0L);
            boolean missed = plannedSeconds > 0 && actualSeconds == 0;
            if (missed) {
                missedDays++;
            }
            days.add(new DayAdherence(
                    date,
                    secondsToMinutes(plannedSeconds),
                    secondsToMinutes(actualSeconds),
                    secondsToMinutes(actualSeconds - plannedSeconds),
                    plannedSeconds > 0 ? ratio(actualSeconds, plannedSeconds) : null,
                    missed));
        }
        days.sort(Comparator.comparing(DayAdherence::date));

        List<BookAdherence> books = bookIds.stream()
                .map(bookId -> {
                    long plannedSeconds = plannedSecondsByBook.getOrDefault(bookId, 0L);
                    long actualSeconds = actualSecondsByBook.getOrDefault(bookId, 0L);
                    return new BookAdherence(
                            bookId,
                            bookTitles.get(bookId),
                            secondsToMinutes(plannedSeconds),
                            secondsToMinutes(actualSeconds),
                            secondsToMinutes(actualSeconds - plannedSeconds),
                            plannedSeconds > 0 ? ratio(actualSeconds, plannedSeconds) : null);
                })
                .sorted(Comparator.comparingDouble(BookAdherence::actualMinutes).reversed()
                        .thenComparing(BookAdherence::plannedMinutes, Comparator.reverseOrder())
                        .thenComparing(BookAdherence::bookId,
                                Comparator.nullsFirst(Comparator.naturalOrder())))
                .toList();

        double averageActualPerPlannedDay = plannedDays == 0
                ? 0 : round(totalActualSeconds / 60.0 / plannedDays);
        return new Snapshot(
                true,
                plan.id(),
                plan.version(),
                plan.startDate(),
                plan.endDate(),
                evaluationDate,
                metricsEndDate,
                plannedDays,
                activeActualDays,
                missedDays,
                secondsToMinutes(totalPlannedSeconds),
                secondsToMinutes(totalActualSeconds),
                averageActualPerPlannedDay,
                totalPlannedSeconds > 0 ? ratio(totalActualSeconds, totalPlannedSeconds) : 0,
                List.copyOf(days),
                books);
    }

    private double ratio(long actual, long planned) {
        return round((double) actual / planned);
    }

    private double secondsToMinutes(long seconds) {
        return round(seconds / 60.0);
    }

    private double round(double value) {
        return Math.round(value * 100.0) / 100.0;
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

    public record Query(LocalDate evaluationDate) {
        public Query {
            if (evaluationDate == null) {
                throw new IllegalArgumentException("evaluationDate is required");
            }
        }
    }

    public record Snapshot(
            boolean hasPlan,
            Long planId,
            Long planVersion,
            LocalDate planStartDate,
            LocalDate planEndDate,
            LocalDate evaluationDate,
            LocalDate metricsEndDate,
            int plannedDays,
            int activeActualDays,
            int missedPlanDays,
            double plannedMinutes,
            double actualMinutes,
            double averageActualMinutesPerPlannedDay,
            double adherenceRatio,
            List<DayAdherence> days,
            List<BookAdherence> books) {
        public Snapshot {
            days = List.copyOf(days);
            books = List.copyOf(books);
        }

        static Snapshot none(LocalDate evaluationDate) {
            return new Snapshot(false, null, null, null, null, evaluationDate, null,
                    0, 0, 0, 0, 0, 0, 0, List.of(), List.of());
        }

        static Snapshot empty(ReadingPlan plan, LocalDate evaluationDate) {
            return new Snapshot(true, plan.id(), plan.version(), plan.startDate(), plan.endDate(),
                    evaluationDate, plan.startDate().minusDays(1),
                    0, 0, 0, 0, 0, 0, 0, List.of(), List.of());
        }
    }

    public record DayAdherence(
            LocalDate date,
            double plannedMinutes,
            double actualMinutes,
            double deltaMinutes,
            Double adherenceRatio,
            boolean missed) {
    }

    public record BookAdherence(
            Long bookId,
            String bookTitle,
            double plannedMinutes,
            double actualMinutes,
            double deltaMinutes,
            Double adherenceRatio) {
    }
}
