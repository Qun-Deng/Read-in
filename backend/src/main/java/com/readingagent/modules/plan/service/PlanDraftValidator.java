package com.readingagent.modules.plan.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.plan.model.InitialPlanInput;
import com.readingagent.modules.plan.model.PlanDraft;
import com.readingagent.modules.plan.model.PlanRankingResponse;
import com.readingagent.modules.plan.persistence.PlanToolMapper;
import com.readingagent.modules.plan.tool.PlanBookOutlineTool;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class PlanDraftValidator {
    private final PlanToolMapper mapper;

    public PlanDraftValidator(PlanToolMapper mapper) {
        this.mapper = mapper;
    }

    public List<PlanBookOutlineTool.BookOutline> eligibleBooks(
            InitialPlanInput input, PlanBookOutlineTool.Snapshot outline) {
        return eligibleBooks(new HashSet<>(input.selectedBookIds()), outline);
    }

    public List<PlanBookOutlineTool.BookOutline> eligibleBooks(
            Set<Long> selectedBookIds, PlanBookOutlineTool.Snapshot outline) {
        Set<Long> selected = new HashSet<>(selectedBookIds);
        return outline.books().stream()
                .filter(book -> "READY".equals(book.parseStatus()))
                .filter(book -> !book.chapters().isEmpty())
                .filter(book -> "READING".equals(book.readingStatus())
                        || ("UNREAD".equals(book.readingStatus()) && selected.contains(book.bookId())))
                .toList();
    }

    public PlanRankingResponse normalizeRanking(
            PlanRankingResponse ranking, List<PlanBookOutlineTool.BookOutline> candidates) {
        Map<Long, Integer> modelOrder = new HashMap<>();
        for (Long bookId : ranking.bookIds()) {
            if (bookId != null) {
                modelOrder.putIfAbsent(bookId, modelOrder.size());
            }
        }
        List<PlanBookOutlineTool.BookOutline> ordered = new ArrayList<>(candidates);
        ordered.sort(Comparator
                .comparingInt((PlanBookOutlineTool.BookOutline book) ->
                        "READING".equals(book.readingStatus()) ? 0 : 1)
                .thenComparingInt(book -> modelOrder.getOrDefault(book.bookId(), Integer.MAX_VALUE))
                .thenComparingLong(PlanBookOutlineTool.BookOutline::bookId));
        return new PlanRankingResponse(
                ordered.stream().map(PlanBookOutlineTool.BookOutline::bookId).toList(),
                ranking.intensity());
    }

    public void validate(InitialPlanInput input, PlanDraft draft) {
        if (draft == null) {
            throw new BusinessException(409, "Plan draft is missing");
        }
        if (!input.startDate().equals(draft.startDate())
                || !input.endDate().equals(draft.endDate())
                || input.dailyMinutes() != draft.dailyMinutes()) {
            throw new BusinessException(409, "Plan draft does not match the request");
        }
        long days = ChronoUnit.DAYS.between(draft.startDate(), draft.endDate()) + 1;
        if (days < 7 || days > 30) {
            throw new BusinessException(409, "Plan draft duration is outside the allowed range");
        }
        if (draft.items().isEmpty() || draft.items().size() > 60) {
            throw new BusinessException(409, "Plan draft must contain between 1 and 60 items");
        }
        if (new LinkedHashSet<>(draft.rankedBookIds()).size() != draft.rankedBookIds().size()) {
            throw new BusinessException(409, "Plan ranking contains duplicate books");
        }

        Long userId = currentUserId();
        Map<LocalDate, Integer> minutesByDate = new HashMap<>();
        Map<LocalDate, Set<Integer>> positionsByDate = new HashMap<>();
        Set<String> slots = new HashSet<>();
        Set<PlanToolMapper.ChunkCoordinate> coordinates = new HashSet<>();
        for (PlanDraft.Item item : draft.items()) {
            validateItem(draft, item);
            String slot = item.scheduledDate() + ":" + item.position();
            if (!slots.add(slot)) {
                throw new BusinessException(409, "Plan draft contains duplicate daily positions");
            }
            int minutes = minutesByDate.merge(
                    item.scheduledDate(), item.plannedMinutes(), Integer::sum);
            if (minutes > draft.dailyMinutes()) {
                throw new BusinessException(409, "Plan draft exceeds the daily minute limit");
            }
            positionsByDate.computeIfAbsent(item.scheduledDate(), ignored -> new HashSet<>())
                    .add(item.position());
            coordinates.add(new PlanToolMapper.ChunkCoordinate(
                    item.bookId(), item.startChunkIndex()));
            coordinates.add(new PlanToolMapper.ChunkCoordinate(
                    item.bookId(), item.endChunkIndex()));
        }
        if (positionsByDate.values().stream().anyMatch(positions ->
                positions.contains(2) && !positions.contains(1))) {
            throw new BusinessException(409, "Plan draft daily positions must start at one");
        }

        Set<String> available = mapper.chunks(userId, List.copyOf(coordinates)).stream()
                .map(row -> key(row.bookId(), row.chunkIndex(), row.spineIndex()))
                .collect(Collectors.toSet());
        for (PlanDraft.Item item : draft.items()) {
            if (!available.contains(key(
                    item.bookId(), item.startChunkIndex(), item.startSpineIndex()))
                    || !available.contains(key(
                    item.bookId(), item.endChunkIndex(), item.endSpineIndex()))) {
                throw new BusinessException(409, "Plan draft references an unavailable book range");
            }
        }
    }

    private String key(long bookId, int chunkIndex, int spineIndex) {
        return bookId + ":" + spineIndex + ":" + chunkIndex;
    }

    private void validateItem(PlanDraft draft, PlanDraft.Item item) {
        if (item.bookId() <= 0
                || item.scheduledDate() == null
                || item.scheduledDate().isBefore(draft.startDate())
                || item.scheduledDate().isAfter(draft.endDate())
                || item.startSpineIndex() <= 0
                || item.endSpineIndex() < item.startSpineIndex()
                || item.startChunkIndex() < 0
                || item.endChunkIndex() < item.startChunkIndex()
                || item.plannedMinutes() < 1
                || item.plannedMinutes() > draft.dailyMinutes()
                || item.position() < 1
                || item.position() > 2) {
            throw new BusinessException(409, "Plan draft contains an invalid item");
        }
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }
}
