package com.readingagent.modules.plan.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.plan.model.InitialPlanInput;
import com.readingagent.modules.plan.model.PlanDraft;
import com.readingagent.modules.plan.model.PlanRankingResponse;
import com.readingagent.modules.plan.tool.PlanBookOutlineTool;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class DeterministicPlanAllocator {
    private final int charsPerMinute;

    public DeterministicPlanAllocator(
            @Value("${plan.agent.chars-per-minute:500}") int charsPerMinute) {
        if (charsPerMinute < 100 || charsPerMinute > 5000) {
            throw new IllegalArgumentException("charsPerMinute must be between 100 and 5000");
        }
        this.charsPerMinute = charsPerMinute;
    }

    public PlanDraft allocate(
            InitialPlanInput input,
            PlanRankingResponse ranking,
            List<PlanBookOutlineTool.BookOutline> rankedBooks,
            boolean chaptersTruncated) {
        return allocate(
                input.startDate(), input.days(), input.dailyMinutes(),
                ranking, rankedBooks, chaptersTruncated, Map.of());
    }

    public PlanDraft allocate(
            InitialPlanInput input,
            PlanRankingResponse ranking,
            List<PlanBookOutlineTool.BookOutline> rankedBooks,
            boolean chaptersTruncated,
            Map<Long, Integer> dailyMinuteCaps) {
        return allocate(
                input.startDate(), input.days(), input.dailyMinutes(),
                ranking, rankedBooks, chaptersTruncated, dailyMinuteCaps);
    }

    public PlanDraft allocate(
            LocalDate startDate,
            int planningDays,
            int dailyMinutes,
            PlanRankingResponse ranking,
            List<PlanBookOutlineTool.BookOutline> rankedBooks,
            boolean chaptersTruncated,
            Map<Long, Integer> dailyMinuteCaps) {
        if (planningDays < 1 || planningDays > 30) {
            throw new IllegalArgumentException("planningDays must be between 1 and 30");
        }
        if (dailyMinutes < 1 || dailyMinutes > 120) {
            throw new IllegalArgumentException("dailyMinutes must be between 1 and 120");
        }
        List<BookCursor> books = rankedBooks.stream()
                .map(book -> new BookCursor(
                        book,
                        charsPerMinute,
                        dailyMinuteCaps.getOrDefault(book.bookId(), dailyMinutes)))
                .filter(BookCursor::hasContent)
                .toList();
        if (books.isEmpty()) {
            throw new BusinessException(409, "No parsed chapter content is available for planning");
        }

        List<PlanDraft.Item> items = new ArrayList<>();
        int bookIndex = 0;
        for (int dayOffset = 0; dayOffset < planningDays && bookIndex < books.size(); dayOffset++) {
            LocalDate date = startDate.plusDays(dayOffset);
            int remainingMinutes = dailyMinutes;
            int position = 1;
            while (remainingMinutes > 0 && position <= 2 && bookIndex < books.size()) {
                BookCursor book = books.get(bookIndex);
                BookCursor.Segment segment = book.take(remainingMinutes, date, position);
                if (segment == null) {
                    bookIndex++;
                    continue;
                }
                items.add(new PlanDraft.Item(
                        book.book.bookId(),
                        book.book.title(),
                        date,
                        segment.startSpine,
                        segment.startChunk,
                        segment.endSpine,
                        segment.endChunk,
                        segment.minutes,
                        position,
                        segment.startChapterTitle,
                        segment.endChapterTitle));
                remainingMinutes -= segment.minutes;
                position++;
                if (!book.hasContent()) {
                    bookIndex++;
                } else {
                    break;
                }
            }
        }
        if (items.isEmpty()) {
            throw new BusinessException(409, "No plan items could be allocated");
        }
        boolean overCapacity = chaptersTruncated
                || books.stream().anyMatch(BookCursor::hasContent);
        return new PlanDraft(
                startDate,
                startDate.plusDays(planningDays - 1L),
                dailyMinutes,
                charsPerMinute,
                true,
                overCapacity,
                ranking.intensity(),
                ranking.bookIds(),
                items,
                null);
    }

    private static final class BookCursor {
        private final PlanBookOutlineTool.BookOutline book;
        private final int charsPerMinute;
        private final int dailyMinuteCap;
        private final List<PlanBookOutlineTool.Chapter> chapters;
        private final Set<String> boilerplateTitles;
        private int chapterIndex;
        private int nextChunkIndex;
        private long remainingCharacters;

        private BookCursor(
                PlanBookOutlineTool.BookOutline book, int charsPerMinute, int dailyMinuteCap) {
            this.book = book;
            this.charsPerMinute = charsPerMinute;
            this.dailyMinuteCap = Math.max(1, dailyMinuteCap);
            this.chapters = planningChapters(book);
            this.boilerplateTitles = detectBoilerplateTitles(book.chapters());
            if (!chapters.isEmpty()) {
                moveToChapter(0);
            }
        }

        private static Set<String> detectBoilerplateTitles(List<PlanBookOutlineTool.Chapter> allChapters) {
            int total = allChapters.size();
            if (total < 3) {
                return Set.of();
            }
            Map<String, Integer> counts = new HashMap<>();
            for (PlanBookOutlineTool.Chapter chapter : allChapters) {
                String title = chapter.title() == null ? "" : chapter.title().trim();
                if (!title.isEmpty()) {
                    counts.merge(title, 1, Integer::sum);
                }
            }
            Set<String> boilerplate = new HashSet<>();
            for (Map.Entry<String, Integer> entry : counts.entrySet()) {
                if (entry.getValue() >= 3 && entry.getValue() * 2 >= total) {
                    boilerplate.add(entry.getKey());
                }
            }
            return boilerplate;
        }

        private String displayChapterTitle(String rawTitle) {
            if (rawTitle == null) {
                return null;
            }
            String trimmed = rawTitle.trim();
            if (trimmed.isEmpty()
                    || "unnamed chapter".equalsIgnoreCase(trimmed)
                    || boilerplateTitles.contains(trimmed)) {
                return null;
            }
            return trimmed;
        }

        private List<PlanBookOutlineTool.Chapter> planningChapters(
                PlanBookOutlineTool.BookOutline source) {
            Integer currentSpine = source.currentSpineIndex();
            if (currentSpine == null) {
                return source.chapters().stream()
                        .sorted(Comparator.comparingInt(PlanBookOutlineTool.Chapter::spineIndex))
                        .toList();
            }
            // PlanToolMapper places chapters >= currentSpine first and appends earlier chapters
            // in descending order; filter strictly to currentSpine and onward in ascending order
            // so the allocator never wraps backwards into already-read chapters.
            List<PlanBookOutlineTool.Chapter> remaining = source.chapters().stream()
                    .filter(chapter -> chapter.spineIndex() >= currentSpine)
                    .sorted(Comparator.comparingInt(PlanBookOutlineTool.Chapter::spineIndex))
                    .toList();
            if (!remaining.isEmpty()) {
                return remaining;
            }
            return source.chapters().stream()
                    .sorted(Comparator.comparingInt(PlanBookOutlineTool.Chapter::spineIndex))
                    .toList();
        }

        private boolean hasContent() {
            return chapterIndex < chapters.size() && remainingCharacters > 0;
        }

        private Segment take(int maxMinutes, LocalDate date, int position) {
            if (!hasContent()) {
                return null;
            }
            Segment segment = new Segment(date, position);
            int remainingMinutes = Math.min(maxMinutes, dailyMinuteCap);
            while (remainingMinutes > 0 && hasContent()) {
                PlanBookOutlineTool.Chapter chapter = chapters.get(chapterIndex);
                int chapterMinutes = minutes(remainingCharacters);
                int takeMinutes = Math.min(remainingMinutes, chapterMinutes);
                int chunks = nextChunkIndexToEnd(chapter);
                int takeChunks = takeMinutes >= chapterMinutes
                        ? chunks
                        : Math.max(1, (int) Math.ceil((double) chunks * takeMinutes / chapterMinutes));
                long takeCharacters = takeMinutes >= chapterMinutes
                        ? remainingCharacters
                        : Math.max(1, Math.round(
                                (double) remainingCharacters * takeMinutes / chapterMinutes));

                segment.extend(chapter.spineIndex(), displayChapterTitle(chapter.title()),
                        nextChunkIndex, nextChunkIndex + takeChunks - 1, takeMinutes);
                remainingMinutes -= takeMinutes;
                nextChunkIndex += takeChunks;
                remainingCharacters -= takeCharacters;
                if (nextChunkIndex > chapter.endChunkIndex()) {
                    moveToChapter(chapterIndex + 1);
                }
            }
            return segment.minutes == 0 ? null : segment;
        }

        private int nextChunkIndexToEnd(PlanBookOutlineTool.Chapter chapter) {
            return chapter.endChunkIndex() - nextChunkIndex + 1;
        }

        private int minutes(long characters) {
            return Math.max(1, (int) Math.ceil((double) characters / charsPerMinute));
        }

        private void moveToChapter(int index) {
            chapterIndex = index;
            if (index >= chapters.size()) {
                remainingCharacters = 0;
                return;
            }
            PlanBookOutlineTool.Chapter chapter = chapters.get(index);
            nextChunkIndex = chapter.startChunkIndex();
            remainingCharacters = Math.max(1, chapter.approxCharacters());
        }

        private static final class Segment {
            private final LocalDate date;
            private final int position;
            private int startSpine;
            private int startChunk;
            private int endSpine;
            private int endChunk;
            private String startChapterTitle;
            private String endChapterTitle;
            private int minutes;

            private Segment(LocalDate date, int position) {
                this.date = date;
                this.position = position;
            }

            private void extend(
                    int spine, String chapterTitle, int startChunk, int endChunk, int minutes) {
                if (this.minutes == 0) {
                    this.startSpine = spine;
                    this.startChunk = startChunk;
                    this.startChapterTitle = chapterTitle;
                }
                this.endSpine = spine;
                this.endChunk = endChunk;
                this.endChapterTitle = chapterTitle;
                this.minutes += minutes;
            }
        }
    }
}
