package com.readingagent.modules.plan.replan;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.agent.budget.AgentBudgetSpec;
import com.readingagent.modules.agent.budget.AgentRunBudget;
import com.readingagent.modules.plan.model.PlanDraft;
import com.readingagent.modules.plan.model.PlanDraftDiff;
import com.readingagent.modules.plan.model.PlanIntensity;
import com.readingagent.modules.plan.model.PlanRankingResponse;
import com.readingagent.modules.plan.model.ReadingPlan;
import com.readingagent.modules.plan.model.ReadingPlanItem;
import com.readingagent.modules.plan.model.ReplanExplainerInput;
import com.readingagent.modules.plan.model.ReplanInput;
import com.readingagent.modules.plan.model.ReplanTrigger;
import com.readingagent.modules.plan.persistence.ReadingPlanStore;
import com.readingagent.modules.plan.service.DeterministicPlanAllocator;
import com.readingagent.modules.plan.service.PlanDraftValidator;
import com.readingagent.modules.plan.tool.PlanAdherenceTool;
import com.readingagent.modules.plan.tool.PlanBookOutlineTool;
import com.readingagent.modules.plan.tool.PlanProfileTool;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class PlanReplanGenerator {
    private final ReadingPlanStore store;
    private final PlanProfileTool profileTool;
    private final PlanAdherenceTool adherenceTool;
    private final PlanBookOutlineTool outlineTool;
    private final PlanDraftValidator validator;
    private final DeterministicPlanAllocator allocator;
    private final ReplanExplainer explainer;
    private final int maxSteps;
    private final int maxToolCalls;
    private final long timeoutMs;
    private final int bookLimit;
    private final int chaptersPerBook;
    private final int missedDayThreshold;
    private final double targetAdherenceRatio;
    private final double bookUnderperformanceRatio;
    private final double bookMinimumPlannedMinutes;
    private final double reducedTargetRatio;
    private final int minimumReducedDailyMinutes;

    public PlanReplanGenerator(
            ReadingPlanStore store,
            PlanProfileTool profileTool,
            PlanAdherenceTool adherenceTool,
            PlanBookOutlineTool outlineTool,
            PlanDraftValidator validator,
            DeterministicPlanAllocator allocator,
            ReplanExplainer explainer,
            @Value("${plan.replan.max-steps:5}") int maxSteps,
            @Value("${plan.replan.max-tool-calls:3}") int maxToolCalls,
            @Value("${plan.replan.timeout-ms:30000}") long timeoutMs,
            @Value("${plan.agent.book-limit:10}") int bookLimit,
            @Value("${plan.agent.chapters-per-book:20}") int chaptersPerBook,
            @Value("${plan.replan.missed-day-threshold:2}") int missedDayThreshold,
            @Value("${plan.replan.target-adherence-ratio:0.75}") double targetAdherenceRatio,
            @Value("${plan.replan.book-underperformance-ratio:0.60}")
            double bookUnderperformanceRatio,
            @Value("${plan.replan.book-minimum-planned-minutes:20}")
            double bookMinimumPlannedMinutes,
            @Value("${plan.replan.reduced-target-ratio:0.70}") double reducedTargetRatio,
            @Value("${plan.replan.minimum-reduced-daily-minutes:5}")
            int minimumReducedDailyMinutes) {
        if (missedDayThreshold < 1
                || targetAdherenceRatio <= 0 || targetAdherenceRatio > 1
                || bookUnderperformanceRatio <= 0 || bookUnderperformanceRatio > 1
                || bookMinimumPlannedMinutes < 1
                || reducedTargetRatio <= 0 || reducedTargetRatio > 1
                || minimumReducedDailyMinutes < 1) {
            throw new IllegalArgumentException("Invalid plan replanning thresholds");
        }
        this.store = store;
        this.profileTool = profileTool;
        this.adherenceTool = adherenceTool;
        this.outlineTool = outlineTool;
        this.validator = validator;
        this.allocator = allocator;
        this.explainer = explainer;
        this.maxSteps = maxSteps;
        this.maxToolCalls = maxToolCalls;
        this.timeoutMs = timeoutMs;
        this.bookLimit = bookLimit;
        this.chaptersPerBook = chaptersPerBook;
        this.missedDayThreshold = missedDayThreshold;
        this.targetAdherenceRatio = targetAdherenceRatio;
        this.bookUnderperformanceRatio = bookUnderperformanceRatio;
        this.bookMinimumPlannedMinutes = bookMinimumPlannedMinutes;
        this.reducedTargetRatio = reducedTargetRatio;
        this.minimumReducedDailyMinutes = minimumReducedDailyMinutes;
    }

    public Preparation prepare(ReplanTrigger trigger) {
        return prepareAdjusted(trigger, null);
    }

    public Preparation prepareAdjusted(ReplanTrigger trigger, Integer targetDailyMinutes) {
        ReadingPlan basePlan = store.active();
        if (basePlan == null) {
            throw new BusinessException(409, "No active reading plan");
        }
        LocalDate evaluationDate = LocalDate.now();
        LocalDate rescheduleFrom = evaluationDate.plusDays(1);
        if (rescheduleFrom.isAfter(basePlan.endDate())) {
            throw new BusinessException(409, "The active plan has no future dates to replan");
        }

        boolean explicitAdjustment = targetDailyMinutes != null;
        int requestedFutureMinutes = explicitAdjustment
                ? Math.max(minimumReducedDailyMinutes, Math.min(240, targetDailyMinutes))
                : basePlan.dailyMinutes();

        AgentRunBudget budget = new AgentRunBudget(
                new AgentBudgetSpec(maxSteps, maxToolCalls, timeoutMs));
        PlanAdherenceTool.Snapshot adherence = budget.call(
                adherenceTool, new PlanAdherenceTool.Query(evaluationDate));
        if (!explicitAdjustment && (!adherence.hasPlan() || adherence.plannedDays() == 0)) {
            throw new BusinessException(409, "No completed plan days are available for evaluation");
        }
        if (adherence.hasPlan()
                && (!adherence.planId().equals(basePlan.id())
                        || !adherence.planVersion().equals(basePlan.version()))) {
            throw new BusinessException(409, "Active plan changed during evaluation");
        }
        List<ReplanInput.BookAdjustment> adjustments =
                adjustments(basePlan, adherence);
        if (!explicitAdjustment && !requiresReplan(adherence, adjustments)) {
            throw new BusinessException(409, "Plan adherence does not require replanning");
        }

        PlanProfileTool.Snapshot profile = budget.call(
                profileTool, new PlanProfileTool.Query(20));
        List<ReadingPlanItem> planItems = store.items(basePlan.id());
        if (planItems.stream().anyMatch(item -> item.bookId() == null)) {
            throw new BusinessException(
                    409, "Active plan contains a deleted book and cannot be replanned");
        }
        Set<Long> selectedBookIds = planItems.stream()
                .map(ReadingPlanItem::bookId)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        PlanBookOutlineTool.Snapshot outline = budget.call(
                outlineTool, new PlanBookOutlineTool.Query(bookLimit, chaptersPerBook, List.copyOf(selectedBookIds)));
        if (outline.booksTruncated()) {
            throw new BusinessException(409, "在读与原计划书籍合计不能超过 " + bookLimit + " 本");
        }
        List<PlanBookOutlineTool.BookOutline> candidates =
                validator.eligibleBooks(selectedBookIds, outline);
        if (candidates.isEmpty()) {
            throw new BusinessException(409, "No eligible parsed books are available for replanning");
        }
        List<Long> preferredOrder = planItems.stream()
                .filter(item -> !item.scheduledDate().isBefore(rescheduleFrom))
                .map(ReadingPlanItem::bookId)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        List<Long> rankingOrder = new ArrayList<>(preferredOrder);
        candidates.stream().map(PlanBookOutlineTool.BookOutline::bookId)
                .filter(bookId -> !rankingOrder.contains(bookId))
                .forEach(rankingOrder::add);
        PlanRankingResponse normalized = validator.normalizeRanking(
                new PlanRankingResponse(rankingOrder, PlanIntensity.BALANCED), candidates);
        Map<Long, PlanBookOutlineTool.BookOutline> byId = candidates.stream()
                .collect(java.util.stream.Collectors.toMap(
                        PlanBookOutlineTool.BookOutline::bookId, book -> book));
        List<PlanBookOutlineTool.BookOutline> rankedBooks = normalized.bookIds().stream()
                .map(byId::get)
                .toList();

        int planningDays = Math.toIntExact(
                ChronoUnit.DAYS.between(rescheduleFrom, basePlan.endDate()) + 1);
        Map<Long, Integer> caps = explicitAdjustment
                ? Map.of()
                : adjustments.stream().collect(
                        java.util.stream.Collectors.toMap(
                                ReplanInput.BookAdjustment::bookId,
                                ReplanInput.BookAdjustment::futureDailyMinuteCap));
        PlanDraft future = allocator.allocate(
                rescheduleFrom,
                planningDays,
                requestedFutureMinutes,
                normalized,
                rankedBooks,
                outline.chaptersTruncated() || candidates.stream()
                        .anyMatch(book -> book.omittedChapterCount() > 0),
                caps);
        List<PlanDraft.Item> preserved = planItems.stream()
                .filter(item -> item.scheduledDate().isBefore(rescheduleFrom))
                .map(this::draftItem)
                .toList();
        List<PlanDraft.Item> futureItems = future.items();
        PlanDraftDiff diff = diff(
                basePlan, planItems, rescheduleFrom, preserved, futureItems);
        if (diff.changes().isEmpty()) {
            throw new BusinessException(409, "Replanning did not produce any future changes");
        }

        int maxPreservedDayMinutes = preserved.stream()
                .collect(java.util.stream.Collectors.groupingBy(
                        PlanDraft.Item::scheduledDate,
                        java.util.stream.Collectors.summingInt(PlanDraft.Item::plannedMinutes)))
                .values().stream()
                .mapToInt(Integer::intValue)
                .max()
                .orElse(0);
        int draftDailyMinutes = Math.max(requestedFutureMinutes, maxPreservedDayMinutes);

        String dedupKey = dedupKey(
                basePlan, adherence, evaluationDate, rescheduleFrom, adjustments, diff,
                explicitAdjustment ? requestedFutureMinutes : null);
        ReplanInput input = new ReplanInput(
                basePlan.id(),
                basePlan.version(),
                evaluationDate,
                rescheduleFrom,
                trigger,
                preserved.size(),
                adherence.adherenceRatio(),
                adherence.missedPlanDays(),
                adjustments,
                dedupKey);
        List<PlanDraft.Item> fullItems = new ArrayList<>(preserved);
        fullItems.addAll(futureItems);
        fullItems.sort(Comparator.comparing(PlanDraft.Item::scheduledDate)
                .thenComparingInt(PlanDraft.Item::position));
        PlanDraft fullDraft = new PlanDraft(
                basePlan.startDate(),
                basePlan.endDate(),
                draftDailyMinutes,
                future.estimatedCharsPerMinute(),
                true,
                future.overCapacity(),
                PlanIntensity.BALANCED,
                normalized.bookIds(),
                fullItems,
                diff);
        int totalDays = Math.toIntExact(
                ChronoUnit.DAYS.between(basePlan.startDate(), basePlan.endDate()) + 1);
        validator.validate(
                new com.readingagent.modules.plan.model.InitialPlanInput(
                        basePlan.startDate(), totalDays, draftDailyMinutes,
                        List.copyOf(selectedBookIds)),
                fullDraft);
        budget.step();
        return new Preparation(basePlan, input, fullDraft, profile, adherence);
    }

    public String explain(Preparation preparation) {
        return explainer.explain(new ReplanExplainerInput(
                preparation.input,
                preparation.profile,
                preparation.adherence,
                preparation.draft.diff(),
                preparation.input.adjustments()));
    }

    private List<ReplanInput.BookAdjustment> adjustments(
            ReadingPlan basePlan, PlanAdherenceTool.Snapshot adherence) {
        int computedReducedCap = Math.max(
                minimumReducedDailyMinutes,
                (int) Math.floor(basePlan.dailyMinutes() * reducedTargetRatio));
        int reducedCap = Math.min(basePlan.dailyMinutes(), computedReducedCap);
        return adherence.books().stream()
                .filter(book -> book.bookId() != null)
                .filter(book -> book.plannedMinutes() >= bookMinimumPlannedMinutes)
                .filter(book -> book.adherenceRatio() != null
                        && book.adherenceRatio() < bookUnderperformanceRatio)
                .map(book -> new ReplanInput.BookAdjustment(
                        book.bookId(),
                        book.bookTitle(),
                        book.plannedMinutes(),
                        book.actualMinutes(),
                        book.adherenceRatio(),
                        reducedCap))
                .toList();
    }

    private boolean requiresReplan(
            PlanAdherenceTool.Snapshot adherence,
            List<ReplanInput.BookAdjustment> adjustments) {
        return adherence.missedPlanDays() >= missedDayThreshold
                || adherence.adherenceRatio() < targetAdherenceRatio
                || !adjustments.isEmpty();
    }

    private PlanDraftDiff diff(
            ReadingPlan basePlan,
            List<ReadingPlanItem> allItems,
            LocalDate rescheduleFrom,
            List<PlanDraft.Item> preserved,
            List<PlanDraft.Item> futureItems) {
        Map<String, PlanDraft.Item> before = new LinkedHashMap<>();
        allItems.stream()
                .filter(item -> !item.scheduledDate().isBefore(rescheduleFrom))
                .map(this::draftItem)
                .forEach(item -> before.put(slotKey(item), item));
        Map<String, PlanDraft.Item> after = new LinkedHashMap<>();
        futureItems.forEach(item -> after.put(slotKey(item), item));

        Set<String> keys = new LinkedHashSet<>(before.keySet());
        keys.addAll(after.keySet());
        List<PlanDraftDiff.Change> changes = new ArrayList<>();
        int added = 0;
        int removed = 0;
        int modified = 0;
        for (String key : keys.stream().sorted().toList()) {
            PlanDraft.Item oldItem = before.get(key);
            PlanDraft.Item newItem = after.get(key);
            if (oldItem == null) {
                changes.add(new PlanDraftDiff.Change(
                        PlanDraftDiff.Action.ADDED, null, newItem));
                added++;
            } else if (newItem == null) {
                changes.add(new PlanDraftDiff.Change(
                        PlanDraftDiff.Action.REMOVED, oldItem, null));
                removed++;
            } else if (!sameItem(oldItem, newItem)) {
                changes.add(new PlanDraftDiff.Change(
                        PlanDraftDiff.Action.MODIFIED, oldItem, newItem));
                modified++;
            }
        }
        return new PlanDraftDiff(
                basePlan.id(),
                basePlan.version(),
                preserved.size(),
                added,
                removed,
                modified,
                preserved,
                changes);
    }

    private boolean sameItem(PlanDraft.Item left, PlanDraft.Item right) {
        return left.bookId() == right.bookId()
                && left.startSpineIndex() == right.startSpineIndex()
                && left.startChunkIndex() == right.startChunkIndex()
                && left.endSpineIndex() == right.endSpineIndex()
                && left.endChunkIndex() == right.endChunkIndex()
                && left.plannedMinutes() == right.plannedMinutes();
    }

    private PlanDraft.Item draftItem(ReadingPlanItem item) {
        return new PlanDraft.Item(
                item.bookId(),
                item.bookTitle(),
                item.scheduledDate(),
                item.startSpineIndex(),
                item.startChunkIndex(),
                item.endSpineIndex(),
                item.endChunkIndex(),
                item.plannedMinutes(),
                item.position(),
                item.startChapterTitle(),
                item.endChapterTitle());
    }

    private String slotKey(PlanDraft.Item item) {
        return item.scheduledDate() + ":" + item.position();
    }

    private String dedupKey(
            ReadingPlan plan,
            PlanAdherenceTool.Snapshot adherence,
            LocalDate evaluationDate,
            LocalDate rescheduleFrom,
            List<ReplanInput.BookAdjustment> adjustments,
            PlanDraftDiff diff,
            Integer targetDailyMinutes) {
        StringBuilder source = new StringBuilder()
                .append(plan.id()).append(':')
                .append(plan.version()).append(':')
                .append(evaluationDate).append(':')
                .append(rescheduleFrom).append(':')
                .append(adherence.adherenceRatio()).append(':')
                .append(adherence.missedPlanDays()).append(':')
                .append(diff.addedItemCount()).append(':')
                .append(diff.removedItemCount()).append(':')
                .append(diff.modifiedItemCount());
        if (targetDailyMinutes != null) {
            source.append(":target=").append(targetDailyMinutes);
        }
        adjustments.stream()
                .sorted(Comparator.comparingLong(ReplanInput.BookAdjustment::bookId))
                .forEach(adjustment -> source.append(':')
                        .append(adjustment.bookId())
                        .append('=')
                        .append(adjustment.futureDailyMinuteCap()));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(source.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public record Preparation(
            ReadingPlan basePlan,
            ReplanInput input,
            PlanDraft draft,
            PlanProfileTool.Snapshot profile,
            PlanAdherenceTool.Snapshot adherence) {
    }
}
