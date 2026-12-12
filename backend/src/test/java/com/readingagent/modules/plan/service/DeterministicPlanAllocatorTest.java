package com.readingagent.modules.plan.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.readingagent.modules.plan.model.InitialPlanInput;
import com.readingagent.modules.plan.model.PlanDraft;
import com.readingagent.modules.plan.model.PlanIntensity;
import com.readingagent.modules.plan.model.PlanRankingResponse;
import com.readingagent.modules.plan.persistence.PlanToolMapper;
import com.readingagent.modules.plan.tool.PlanBookOutlineTool;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class DeterministicPlanAllocatorTest {
    private final PlanDraftValidator validator = new PlanDraftValidator(mock(PlanToolMapper.class));
    private final DeterministicPlanAllocator allocator = new DeterministicPlanAllocator(500);

    @Test
    void deterministicEligibilityAndRankingKeepReadingBeforeSelectedUnread() {
        InitialPlanInput input = new InitialPlanInput(
                LocalDate.of(2026, 12, 7), 7, 20, List.of(2L));
        PlanBookOutlineTool.Snapshot outline = new PlanBookOutlineTool.Snapshot(
                List.of(
                        book(1L, "Reading", "READING", 1, 1, 40_000),
                        book(2L, "Selected unread", "UNREAD", null, 1, 40_000),
                        book(3L, "Unselected unread", "UNREAD", null, 1, 40_000),
                        book(4L, "Finished", "FINISHED", null, 1, 40_000)),
                false,
                false);

        var eligible = validator.eligibleBooks(input, outline);
        var normalized = validator.normalizeRanking(
                new PlanRankingResponse(List.of(2L, 1L, 999L), PlanIntensity.LIGHT),
                eligible);

        assertThat(eligible).extracting(PlanBookOutlineTool.BookOutline::bookId)
                .containsExactly(1L, 2L);
        assertThat(normalized.bookIds()).containsExactly(1L, 2L);
        assertThat(normalized.intensity()).isEqualTo(PlanIntensity.LIGHT);
    }

    @Test
    void splitsChapterChunksWithinDailyLimitAndReportsOverCapacity() {
        InitialPlanInput input = new InitialPlanInput(
                LocalDate.of(2026, 12, 7), 7, 10, List.of());
        PlanBookOutlineTool.BookOutline book = new PlanBookOutlineTool.BookOutline(
                1L, "Long chapter", "READING", new BigDecimal("10"), 1, "READY",
                List.of(new PlanBookOutlineTool.Chapter(
                        1, "Chapter", 0, 199, 50_000)),
                0);

        PlanDraft draft = allocator.allocate(
                input,
                new PlanRankingResponse(List.of(1L), PlanIntensity.BALANCED),
                List.of(book),
                false);

        assertThat(draft.estimated()).isTrue();
        assertThat(draft.overCapacity()).isTrue();
        assertThat(draft.items()).hasSize(7);
        assertThat(draft.items()).allSatisfy(item -> {
            assertThat(item.plannedMinutes()).isLessThanOrEqualTo(10);
            assertThat(item.startSpineIndex()).isEqualTo(1);
            assertThat(item.startChunkIndex()).isLessThanOrEqualTo(item.endChunkIndex());
        });
        assertThat(draft.items().getFirst().startChunkIndex()).isZero();
        assertThat(draft.items().getFirst().endChunkIndex()).isEqualTo(19);
        assertThat(draft.items().getLast().startChunkIndex()).isEqualTo(120);
        assertThat(draft.items().getLast().endChunkIndex()).isEqualTo(139);
    }

    @Test
    void usesCurrentSpineAndFillsFromAnotherBook() {
        InitialPlanInput input = new InitialPlanInput(
                LocalDate.of(2026, 12, 7), 7, 20, List.of(2L));
        PlanBookOutlineTool.BookOutline reading = new PlanBookOutlineTool.BookOutline(
                1L, "Reading", "READING", new BigDecimal("50"), 2, "READY",
                List.of(
                        new PlanBookOutlineTool.Chapter(1, "Already read", 0, 0, 5000),
                        new PlanBookOutlineTool.Chapter(2, "Current", 1, 1, 2500)),
                0);
        PlanBookOutlineTool.BookOutline unread = new PlanBookOutlineTool.BookOutline(
                2L, "Next", "UNREAD", BigDecimal.ZERO, null, "READY",
                List.of(new PlanBookOutlineTool.Chapter(1, "Start", 2, 2, 2500)),
                0);

        PlanDraft draft = allocator.allocate(
                input,
                new PlanRankingResponse(List.of(1L, 2L), PlanIntensity.BALANCED),
                List.of(reading, unread),
                false);

        assertThat(draft.items()).hasSize(2);
        assertThat(draft.items().getFirst().startSpineIndex()).isEqualTo(2);
        assertThat(draft.items().getFirst().plannedMinutes()).isEqualTo(5);
        assertThat(draft.items().get(1).bookId()).isEqualTo(2);
        assertThat(draft.items().get(1).plannedMinutes()).isEqualTo(5);
        assertThat(draft.overCapacity()).isFalse();
    }

    @Test
    void neverWrapsBackwardsToEarlierChaptersWhenCurrentSpineIsMidBook() {
        InitialPlanInput input = new InitialPlanInput(
                LocalDate.of(2026, 12, 7), 7, 20, List.of());
        PlanBookOutlineTool.BookOutline midRead = new PlanBookOutlineTool.BookOutline(
                39L, "Mid-book novel", "READING", new BigDecimal("60"), 4, "READY",
                List.of(
                        new PlanBookOutlineTool.Chapter(1, "Ch 1", 0, 10, 5000),
                        new PlanBookOutlineTool.Chapter(2, "Ch 2", 11, 20, 5000),
                        new PlanBookOutlineTool.Chapter(3, "Ch 3", 21, 30, 5000),
                        new PlanBookOutlineTool.Chapter(4, "Ch 4", 31, 40, 5000),
                        new PlanBookOutlineTool.Chapter(5, "Ch 5", 41, 50, 5000)),
                0);

        PlanDraft draft = allocator.allocate(
                input,
                new PlanRankingResponse(List.of(39L), PlanIntensity.BALANCED),
                List.of(midRead),
                false);

        assertThat(draft.items()).isNotEmpty();
        assertThat(draft.items()).allSatisfy(item -> {
            assertThat(item.startSpineIndex()).isGreaterThanOrEqualTo(4);
            assertThat(item.endSpineIndex()).isGreaterThanOrEqualTo(item.startSpineIndex());
            assertThat(item.startChunkIndex()).isLessThanOrEqualTo(item.endChunkIndex());
        });
        assertThat(draft.items().getFirst().startChapterTitle()).isEqualTo("Ch 4");
        assertThat(draft.items().getLast().endChapterTitle()).isEqualTo("Ch 5");
    }

    @Test
    void suppressesBookWideRepeatedBoilerplateTitlesOnDraftItems() {
        InitialPlanInput input = new InitialPlanInput(
                LocalDate.of(2026, 12, 12), 7, 20, List.of());
        PlanBookOutlineTool.BookOutline book = new PlanBookOutlineTool.BookOutline(
                39L, "超时空辉夜姬", "READING", new BigDecimal("60"), 13, "READY",
                List.of(
                        new PlanBookOutlineTool.Chapter(1, "超かぐや姫！", 0, 0, 100),
                        new PlanBookOutlineTool.Chapter(8, "超かぐや姫！", 7, 7, 500),
                        new PlanBookOutlineTool.Chapter(13, "超かぐや姫！", 146, 166, 10_000),
                        new PlanBookOutlineTool.Chapter(14, "超かぐや姫！", 167, 175, 4_000)),
                0);

        PlanDraft draft = allocator.allocate(
                input,
                new PlanRankingResponse(List.of(39L), PlanIntensity.BALANCED),
                List.of(book),
                false);

        assertThat(draft.items()).isNotEmpty();
        assertThat(draft.items()).allSatisfy(item -> {
            assertThat(item.startChapterTitle()).isNull();
            assertThat(item.endChapterTitle()).isNull();
        });
    }

    @Test
    void deserializesLegacyPlanDraftItemJsonWithoutChapterTitles() throws Exception {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        String legacyJson = """
                {
                  "bookId": 39,
                  "bookTitle": "超时空辉夜姬",
                  "scheduledDate": "2026-12-12",
                  "startSpineIndex": 13,
                  "startChunkIndex": 146,
                  "endSpineIndex": 13,
                  "endChunkIndex": 166,
                  "plannedMinutes": 20,
                  "position": 1
                }
                """;

        PlanDraft.Item parsed = mapper.readValue(legacyJson, PlanDraft.Item.class);

        assertThat(parsed.bookId()).isEqualTo(39L);
        assertThat(parsed.startSpineIndex()).isEqualTo(13);
        assertThat(parsed.startChapterTitle()).isNull();
        assertThat(parsed.endChapterTitle()).isNull();
    }

    private PlanBookOutlineTool.BookOutline book(
            long id, String title, String status, Integer spine, int chapter, long characters) {
        return new PlanBookOutlineTool.BookOutline(
                id, title, status, BigDecimal.ZERO, spine, "READY",
                List.of(new PlanBookOutlineTool.Chapter(
                        1, "Chapter " + chapter, chapter - 1, chapter - 1, characters)),
                0);
    }
}
