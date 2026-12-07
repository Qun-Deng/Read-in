package com.readingagent.modules.plan.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.plan.model.InitialPlanInput;
import com.readingagent.modules.plan.model.PlanDraft;
import com.readingagent.modules.plan.model.PlanRankingResponse;
import com.readingagent.modules.plan.tool.PlanBookOutlineTool;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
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
        List<BookCursor> books = rankedBooks.stream()
                .map(book -> new BookCursor(book, charsPerMinute))
                .filter(BookCursor::hasContent)
                .toList();
        if (books.isEmpty()) {
            throw new BusinessException(409, "No parsed chapter content is available for planning");
        }

        List<PlanDraft.Item> items = new ArrayList<>();
        int bookIndex = 0;
        for (int dayOffset = 0; dayOffset < input.days() && bookIndex < books.size(); dayOffset++) {
            LocalDate date = input.startDate().plusDays(dayOffset);
            int remainingMinutes = input.dailyMinutes();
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
                        position));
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
                input.startDate(),
                input.endDate(),
                input.dailyMinutes(),
                charsPerMinute,
                true,
                overCapacity,
                ranking.intensity(),
                ranking.bookIds(),
                items);
    }

    private static final class BookCursor {
        private final PlanBookOutlineTool.BookOutline book;
        private final int charsPerMinute;
        private final List<PlanBookOutlineTool.Chapter> chapters;
        private int chapterIndex;
        private int nextChunkIndex;
        private long remainingCharacters;

        private BookCursor(PlanBookOutlineTool.BookOutline book, int charsPerMinute) {
            this.book = book;
            this.charsPerMinute = charsPerMinute;
            this.chapters = planningChapters(book);
            if (!chapters.isEmpty()) {
                moveToChapter(0);
            }
        }

        private List<PlanBookOutlineTool.Chapter> planningChapters(
                PlanBookOutlineTool.BookOutline source) {
            Integer currentSpine = source.currentSpineIndex();
            if (currentSpine == null) {
                return source.chapters();
            }
            int current = -1;
            for (int index = 0; index < source.chapters().size(); index++) {
                if (source.chapters().get(index).spineIndex() >= currentSpine) {
                    current = index;
                    break;
                }
            }
            return current < 0 ? source.chapters() : source.chapters().subList(current,
                    source.chapters().size());
        }

        private boolean hasContent() {
            return chapterIndex < chapters.size() && remainingCharacters > 0;
        }

        private Segment take(int maxMinutes, LocalDate date, int position) {
            if (!hasContent()) {
                return null;
            }
            Segment segment = new Segment(date, position);
            int remainingMinutes = maxMinutes;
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

                segment.extend(chapter.spineIndex(), nextChunkIndex,
                        nextChunkIndex + takeChunks - 1, takeMinutes);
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
            private int minutes;

            private Segment(LocalDate date, int position) {
                this.date = date;
                this.position = position;
            }

            private void extend(int spine, int startChunk, int endChunk, int minutes) {
                if (this.minutes == 0) {
                    this.startSpine = spine;
                    this.startChunk = startChunk;
                }
                this.endSpine = spine;
                this.endChunk = endChunk;
                this.minutes += minutes;
            }
        }
    }
}
