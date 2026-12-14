package com.readingagent.modules.plan.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.agent.budget.AgentBudgetSpec;
import com.readingagent.modules.agent.budget.AgentRunBudget;
import com.readingagent.modules.plan.model.InitialPlanInput;
import com.readingagent.modules.plan.model.PlanDraft;
import com.readingagent.modules.plan.model.PlanRankerInput;
import com.readingagent.modules.plan.model.PlanRankingResponse;
import com.readingagent.modules.plan.ranking.PlanRanker;
import com.readingagent.modules.plan.tool.PlanBookOutlineTool;
import com.readingagent.modules.plan.tool.PlanProfileTool;
import com.readingagent.modules.plan.tool.PlanReadingBehaviorTool;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class PlanProposalGenerator {
    private final PlanProfileTool profileTool;
    private final PlanReadingBehaviorTool behaviorTool;
    private final PlanBookOutlineTool outlineTool;
    private final PlanRanker ranker;
    private final PlanDraftValidator validator;
    private final DeterministicPlanAllocator allocator;
    private final int maxSteps;
    private final int maxToolCalls;
    private final long timeoutMs;
    private final int bookLimit;
    private final int chaptersPerBook;

    public PlanProposalGenerator(
            PlanProfileTool profileTool,
            PlanReadingBehaviorTool behaviorTool,
            PlanBookOutlineTool outlineTool,
            PlanRanker ranker,
            PlanDraftValidator validator,
            DeterministicPlanAllocator allocator,
            @Value("${plan.agent.max-steps:5}") int maxSteps,
            @Value("${plan.agent.max-tool-calls:3}") int maxToolCalls,
            @Value("${plan.agent.timeout-ms:30000}") long timeoutMs,
            @Value("${plan.agent.book-limit:10}") int bookLimit,
            @Value("${plan.agent.chapters-per-book:20}") int chaptersPerBook) {
        this.profileTool = profileTool;
        this.behaviorTool = behaviorTool;
        this.outlineTool = outlineTool;
        this.ranker = ranker;
        this.validator = validator;
        this.allocator = allocator;
        this.maxSteps = maxSteps;
        this.maxToolCalls = maxToolCalls;
        this.timeoutMs = timeoutMs;
        this.bookLimit = bookLimit;
        this.chaptersPerBook = chaptersPerBook;
    }

    public PlanDraft generate(InitialPlanInput input) {
        AgentRunBudget budget = new AgentRunBudget(
                new AgentBudgetSpec(maxSteps, maxToolCalls, timeoutMs));
        PlanProfileTool.Snapshot profile = budget.call(
                profileTool, new PlanProfileTool.Query(20));
        PlanReadingBehaviorTool.Snapshot behavior = budget.call(
                behaviorTool, new PlanReadingBehaviorTool.Query(java.time.LocalDate.now(), 28));
        PlanBookOutlineTool.Snapshot outline = budget.call(
                outlineTool, new PlanBookOutlineTool.Query(bookLimit, chaptersPerBook, input.selectedBookIds()));
        if (outline.booksTruncated()) {
            throw new BusinessException(409, "在读与手选书籍合计不能超过 " + bookLimit + " 本");
        }
        for (var book : outline.books()) {
            if ("READING".equals(book.readingStatus()) && !"READY".equals(book.parseStatus())) {
                throw new BusinessException(409, "《" + book.title() + "》尚未解析完成，暂时不能生成计划");
            }
        }

        List<PlanBookOutlineTool.BookOutline> candidates =
                validator.eligibleBooks(input, outline);
        if (candidates.isEmpty()) {
            throw new BusinessException(
                    409, "No eligible READING or selected UNREAD books with parsed chapters");
        }
        Set<Long> candidateIds = candidates.stream()
                .map(PlanBookOutlineTool.BookOutline::bookId)
                .collect(Collectors.toSet());
        if (!candidateIds.containsAll(input.selectedBookIds())) {
            throw new BusinessException(409, "Selected books are unavailable for planning");
        }
        PlanRankerInput rankingInput = new PlanRankerInput(
                input, profile, behavior, candidates.stream().map(this::candidate).toList());
        PlanRankingResponse ranking = ranker.rank(rankingInput);
        budget.step();
        PlanRankingResponse normalized = validator.normalizeRanking(ranking, candidates);
        PlanDraft draft = allocator.allocate(
                input, normalized, candidatesByRank(normalized, candidates),
                outline.chaptersTruncated() || candidates.stream()
                        .anyMatch(book -> book.omittedChapterCount() > 0));
        validator.validate(input, draft);
        budget.step();
        return draft;
    }

    private List<PlanBookOutlineTool.BookOutline> candidatesByRank(
            PlanRankingResponse ranking, List<PlanBookOutlineTool.BookOutline> candidates) {
        Map<Long, PlanBookOutlineTool.BookOutline> byId = candidates.stream()
                .collect(Collectors.toMap(
                        PlanBookOutlineTool.BookOutline::bookId, book -> book));
        return ranking.bookIds().stream().map(byId::get).toList();
    }

    private PlanRankerInput.CandidateBook candidate(PlanBookOutlineTool.BookOutline book) {
        int progress = book.progressPercent() == null ? 0 : book.progressPercent().intValue();
        long characters = book.chapters().stream()
                .mapToLong(PlanBookOutlineTool.Chapter::approxCharacters)
                .sum();
        return new PlanRankerInput.CandidateBook(
                book.bookId(),
                book.title(),
                book.readingStatus(),
                progress,
                book.currentSpineIndex(),
                book.chapters().size(),
                characters);
    }
}
