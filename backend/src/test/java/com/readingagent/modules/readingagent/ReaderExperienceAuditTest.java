package com.readingagent.modules.readingagent;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.plan.model.InitialPlanInput;
import com.readingagent.modules.plan.model.PlanDraft;
import com.readingagent.modules.plan.model.PlanIntensity;
import com.readingagent.modules.plan.model.PlanRankingResponse;
import com.readingagent.modules.plan.persistence.PlanToolMapper;
import com.readingagent.modules.plan.service.DeterministicPlanAllocator;
import com.readingagent.modules.plan.service.PlanDraftValidator;
import com.readingagent.modules.plan.tool.PlanBookOutlineTool;
import com.readingagent.modules.readingagent.model.ReadingScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Reader-facing contract audit for the unified companion and plan generation.
 *
 * <p>The plan-generation tests use the real chapter outline of a locally seeded EPUB
 * ({@code 局外人}, 50% read, current chapter spine 11) and verify that wrap-ordered
 * chapters from {@code PlanToolMapper} are normalized into monotonic forward plan items
 * that pass {@link PlanDraftValidator}.
 */
class ReaderExperienceAuditTest {
    private static final long BOOK_ID = 45L;
    private static final LocalDate START = LocalDate.of(2026, 12, 12);
    private static final InitialPlanInput INPUT =
            new InitialPlanInput(START, 7, 20, List.of());
    private static final PlanRankingResponse RANKING =
            new PlanRankingResponse(List.of(BOOK_ID), PlanIntensity.BALANCED);

    @Test
    void wholeBookScopeDoesNotEnableSpoilerGuardByDefault() {
        ReadingScope scope = new ReadingScope(
                ScopeLevel.WHOLE_BOOK, BOOK_ID, 11, null, null, null, null, null, null, false);

        assertThat(scope.effectiveSpoilerGuard()).isFalse();
        assertThat(scope.effectiveLevel()).isEqualTo(ScopeLevel.WHOLE_BOOK);
    }

    @Test
    void allocatorNeverProducesReversedSpineRangeWhenChapterListWrapsAtProgress() {
        PlanDraft draft = new DeterministicPlanAllocator(500).allocate(
                INPUT, RANKING, List.of(book(wrapOrderedChapters())), false);

        assertThat(draft.items()).isNotEmpty();
        assertThat(draft.items()).allSatisfy(item -> {
            assertThat(item.startSpineIndex()).isGreaterThanOrEqualTo(11);
            assertThat(item.endSpineIndex()).isGreaterThanOrEqualTo(item.startSpineIndex());
            assertThat(item.endChunkIndex()).isGreaterThanOrEqualTo(item.startChunkIndex());
            assertThat(item.plannedMinutes()).isBetween(1, 20);
        });
    }

    @Test
    void planDraftValidatorAcceptsMidReadBookPlanDraft() {
        List<PlanBookOutlineTool.Chapter> chapters = wrapOrderedChapters();
        PlanDraft draft = new DeterministicPlanAllocator(500).allocate(
                INPUT, RANKING, List.of(book(chapters)), false);
        PlanToolMapper mapper = mock(PlanToolMapper.class);
        List<PlanToolMapper.ChunkCoordinateRow> rows = chapters.stream()
                .flatMap(ch -> java.util.stream.IntStream.rangeClosed(ch.startChunkIndex(), ch.endChunkIndex())
                        .mapToObj(idx -> new PlanToolMapper.ChunkCoordinateRow(BOOK_ID, idx, ch.spineIndex())))
                .toList();
        when(mapper.chunks(eq(7L), anyList())).thenReturn(rows);
        PlanDraftValidator validator = new PlanDraftValidator(mapper);

        UserContext.setUserId(7L);
        try {
            validator.validate(INPUT, draft);
        } finally {
            UserContext.clear();
        }
    }

    @Test
    void linearChapterOrderProducesMonotonicItems() {
        PlanDraft draft = new DeterministicPlanAllocator(500).allocate(
                INPUT, RANKING, List.of(book(linearChapters())), false);

        assertThat(draft.items()).allSatisfy(item -> {
            assertThat(item.endSpineIndex()).isGreaterThanOrEqualTo(item.startSpineIndex());
            assertThat(item.endChunkIndex()).isGreaterThanOrEqualTo(item.startChunkIndex());
            assertThat(item.plannedMinutes()).isBetween(1, 20);
        });
    }

    private static PlanBookOutlineTool.BookOutline book(List<PlanBookOutlineTool.Chapter> chapters) {
        return new PlanBookOutlineTool.BookOutline(
                BOOK_ID, "alibi", "READING", BigDecimal.valueOf(50), 11, "READY", chapters, 0);
    }

    /**
     * The exact chapter order PlanToolMapper.chapterOutlines yields for a reader at spine 11:
     * chapters at/after progress first, then the beginning of the book.
     */
    private static List<PlanBookOutlineTool.Chapter> wrapOrderedChapters() {
        return List.of(
                chapter(11, 77, 83, 3213),
                chapter(12, 84, 99, 6862),
                chapter(14, 100, 109, 4541),
                chapter(15, 110, 121, 5385),
                chapter(16, 122, 141, 8584),
                chapter(17, 142, 153, 5284),
                chapter(18, 154, 172, 8302),
                chapter(10, 69, 76, 3157),
                chapter(9, 58, 68, 4882),
                chapter(8, 51, 57, 3093),
                chapter(7, 32, 50, 8188),
                chapter(5, 4, 31, 11771),
                chapter(4, 3, 3, 51),
                chapter(3, 2, 2, 208),
                chapter(2, 1, 1, 134),
                chapter(1, 0, 0, 5));
    }

    private static List<PlanBookOutlineTool.Chapter> linearChapters() {
        return List.of(
                chapter(1, 0, 0, 5),
                chapter(2, 1, 1, 134),
                chapter(3, 2, 2, 208),
                chapter(4, 3, 3, 51),
                chapter(5, 4, 31, 11771),
                chapter(7, 32, 50, 8188),
                chapter(8, 51, 57, 3093),
                chapter(9, 58, 68, 4882),
                chapter(10, 69, 76, 3157),
                chapter(11, 77, 83, 3213),
                chapter(12, 84, 99, 6862),
                chapter(14, 100, 109, 4541),
                chapter(15, 110, 121, 5385),
                chapter(16, 122, 141, 8584),
                chapter(17, 142, 153, 5284),
                chapter(18, 154, 172, 8302));
    }

    private static PlanBookOutlineTool.Chapter chapter(int spine, int start, int end, long chars) {
        return new PlanBookOutlineTool.Chapter(spine, "Chapter " + spine, start, end, chars);
    }
}
