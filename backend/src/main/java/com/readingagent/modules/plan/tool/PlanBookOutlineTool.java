package com.readingagent.modules.plan.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.plan.persistence.PlanToolMapper;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class PlanBookOutlineTool
        implements ReadOnlyAgentTool<PlanBookOutlineTool.Query, PlanBookOutlineTool.Snapshot> {
    private static final int MAX_BOOKS = 20;
    private static final int MAX_CHAPTERS_PER_BOOK = 200;
    private static final int MAX_TOTAL_CHAPTERS = 200;

    private final PlanToolMapper mapper;

    public PlanBookOutlineTool(PlanToolMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Snapshot execute(Query input) {
        Long userId = currentUserId();
        List<PlanToolMapper.BookOutlineRow> rows = mapper.bookOutlines(
                userId, input.bookLimit() + 1, input.selected());
        boolean booksTruncated = rows.size() > input.bookLimit();
        List<PlanToolMapper.BookOutlineRow> includedBooks = rows.stream()
                .limit(input.bookLimit())
                .toList();
        if (includedBooks.isEmpty()) {
            return new Snapshot(List.of(), false, false);
        }

        Map<Long, List<PlanToolMapper.ChapterOutlineRow>> chaptersByBook =
                mapper.chapterOutlines(
                                userId,
                                includedBooks.stream().map(PlanToolMapper.BookOutlineRow::bookId).toList(),
                                input.chaptersPerBook() + 1)
                        .stream()
                        .collect(Collectors.groupingBy(
                                PlanToolMapper.ChapterOutlineRow::bookId,
                                LinkedHashMap::new,
                                Collectors.toList()));
        boolean chaptersTruncated = false;
        List<BookOutline> books = new java.util.ArrayList<>();
        for (PlanToolMapper.BookOutlineRow row : includedBooks) {
            List<PlanToolMapper.ChapterOutlineRow> available =
                    chaptersByBook.getOrDefault(row.bookId(), List.of());
            List<Chapter> chapters = available.stream()
                    .limit(input.chaptersPerBook())
                    .map(this::chapter)
                    .toList();
            int totalChapters = available.isEmpty() ? 0 : available.getFirst().totalChapters();
            int omittedChapters = Math.max(0, totalChapters - chapters.size());
            chaptersTruncated |= omittedChapters > 0;
            books.add(new BookOutline(
                    row.bookId(),
                    row.title(),
                    row.readingStatus(),
                    row.progressPercent(),
                    row.spineIndex(),
                    row.parseStatus(),
                    chapters,
                    omittedChapters));
        }
        return new Snapshot(List.copyOf(books), booksTruncated, chaptersTruncated);
    }

    private Chapter chapter(PlanToolMapper.ChapterOutlineRow row) {
        return new Chapter(
                row.spineIndex(),
                row.chapterTitle(),
                row.startChunkIndex(),
                row.endChunkIndex(),
                valueOrZero(row.approxCharacters()));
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

    public record Query(int bookLimit, int chaptersPerBook, List<Long> selected) {
        // Generic outline queries inspect the shelf. Planning filters candidates before LIMIT.
        public Query(int bookLimit, int chaptersPerBook) {
            this(bookLimit, chaptersPerBook, null);
        }

        public Query {
            if (bookLimit < 1 || bookLimit > MAX_BOOKS) {
                throw new IllegalArgumentException("bookLimit must be between 1 and 20");
            }
            if (chaptersPerBook < 1 || chaptersPerBook > MAX_CHAPTERS_PER_BOOK) {
                throw new IllegalArgumentException(
                        "chaptersPerBook must be between 1 and 200");
            }
            if ((long) bookLimit * chaptersPerBook > MAX_TOTAL_CHAPTERS) {
                throw new IllegalArgumentException(
                        "bookLimit multiplied by chaptersPerBook must not exceed 200");
            }
        }
    }

    public record Snapshot(
            List<BookOutline> books,
            boolean booksTruncated,
            boolean chaptersTruncated) {
        public Snapshot {
            books = List.copyOf(books);
        }
    }

    public record BookOutline(
            long bookId,
            String title,
            String readingStatus,
            BigDecimal progressPercent,
            Integer currentSpineIndex,
            String parseStatus,
            List<Chapter> chapters,
            int omittedChapterCount) {
        public BookOutline {
            chapters = List.copyOf(chapters);
        }
    }

    public record Chapter(
            int spineIndex,
            String title,
            int startChunkIndex,
            int endChunkIndex,
            long approxCharacters) {
    }
}
