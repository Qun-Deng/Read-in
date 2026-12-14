package com.readingagent.modules.reading.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.book.mapper.BookMapper;
import com.readingagent.modules.book.model.ReadingStatus;
import com.readingagent.modules.book.model.entity.Book;
import com.readingagent.modules.reading.mapper.ReadingProgressMapper;
import com.readingagent.modules.reading.mapper.ReadingSessionMapper;
import com.readingagent.modules.reading.model.dto.UpdateProgressRequest;
import com.readingagent.modules.reading.model.dto.RecordSessionRequest;
import com.readingagent.modules.reading.model.dto.ReviewPeriod;
import com.readingagent.modules.reading.model.vo.ReadingPatternsVO;
import com.readingagent.modules.reading.model.vo.ReadingPatternsVO.BookTotal;
import com.readingagent.modules.reading.model.vo.ReadingPatternsVO.HourTotal;
import com.readingagent.modules.reading.model.entity.ReadingProgress;
import com.readingagent.modules.reading.model.entity.ReadingSession;
import com.readingagent.modules.reading.model.vo.ReadingProgressVO;
import com.readingagent.modules.reading.model.vo.ReadingSessionVO;
import com.readingagent.modules.reading.model.vo.DailyReadingVO;
import com.readingagent.modules.reading.model.vo.ReadingTotalsVO;
import com.readingagent.modules.reading.model.vo.ReadingStatsVO;
import com.readingagent.modules.reading.service.ReadingService;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReadingServiceImpl implements ReadingService {
    private static final BigDecimal FINISHED_THRESHOLD = new BigDecimal("99.00");
    private static final String BOOK_NOT_FOUND_MESSAGE = "\u4e66\u7c4d\u4e0d\u5b58\u5728";
    private static final Duration MAX_CLOCK_SKEW = Duration.ofMinutes(5);

    private final ReadingProgressMapper progressMapper;
    private final ReadingSessionMapper sessionMapper;
    private final BookMapper bookMapper;

    public ReadingServiceImpl(ReadingProgressMapper progressMapper,
                              ReadingSessionMapper sessionMapper,
                              BookMapper bookMapper) {
        this.progressMapper = progressMapper;
        this.sessionMapper = sessionMapper;
        this.bookMapper = bookMapper;
    }

    @Override
    @Transactional
    public ReadingProgressVO updateProgress(Long bookId, UpdateProgressRequest request) {
        Long userId = currentUserId();
        requireOwnedBook(userId, bookId);
        if (request.clientUpdatedAt().isAfter(OffsetDateTime.now(ZoneOffset.UTC).plus(MAX_CLOCK_SKEW))) {
            throw new BusinessException("clientUpdatedAt is too far in the future");
        }

        ReadingProgress winning = progressMapper.upsert(
                userId, bookId, request.cfi().trim(), request.progressPercent(),
                request.spineIndex(), request.clientUpdatedAt());
        if (winning == null) {
            ReadingProgress current = progressMapper.selectOwned(userId, bookId);
            if (current == null) {
                throw new IllegalStateException("Conflicting progress row disappeared");
            }
            return ReadingProgressVO.from(current);
        }

        updateBookStatus(userId, bookId, winning.getProgressPercent());
        return ReadingProgressVO.from(winning);
    }

    @Override
    public ReadingProgressVO getProgress(Long bookId) {
        Long userId = currentUserId();
        requireOwnedBook(userId, bookId);
        ReadingProgress progress = progressMapper.selectOwned(userId, bookId);
        return progress == null ? null : ReadingProgressVO.from(progress, sessionMapper.lastReadAt(userId, bookId));
    }

    @Override
    @Transactional
    public ReadingSessionVO recordSession(Long bookId, RecordSessionRequest request) {
        Long userId = currentUserId();
        requireOwnedBook(userId, bookId);
        if (request.startedAt().isAfter(OffsetDateTime.now(ZoneOffset.UTC).plus(MAX_CLOCK_SKEW))) {
            throw new BusinessException("startedAt is too far in the future");
        }
        // PostgreSQL timestamps retain microseconds. Normalize before both persistence and replay.
        OffsetDateTime startedAt = request.startedAt().truncatedTo(ChronoUnit.MICROS);
        LocalDateTime localStartedAt = request.timezoneOffsetMinutes() == null
                ? null
                : startedAt.toInstant()
                        .atOffset(ZoneOffset.ofTotalSeconds(request.timezoneOffsetMinutes() * 60))
                        .toLocalDateTime();
        if (localStartedAt != null) {
            if (!localStartedAt.toLocalDate().equals(request.readDate())) {
                throw new BusinessException("readDate must match the timezone-adjusted startedAt");
            }
        } else if (Math.abs(ChronoUnit.DAYS.between(
                request.startedAt().toLocalDate(), request.readDate())) > 1) {
            throw new BusinessException("readDate must be within one day of startedAt");
        }

        Long insertedId = sessionMapper.insertIdempotent(
                userId, bookId, request.clientSessionId(), startedAt,
                request.readDate(), localStartedAt, request.durationSeconds());
        ReadingSession stored = sessionMapper.selectByClientSession(
                userId, request.clientSessionId());
        if (stored == null) {
            throw new IllegalStateException("Conflicting reading session disappeared");
        }
        boolean sameSession = stored.getBookId().equals(bookId)
                && stored.getDurationSeconds().equals(request.durationSeconds())
                && stored.getStartedAt().isEqual(startedAt)
                && stored.getReadDate().equals(request.readDate())
                && Objects.equals(stored.getLocalStartedAt(), localStartedAt);
        if (insertedId == null && !sameSession) {
            throw new BusinessException(409, "clientSessionId was already used for another session");
        }
        return ReadingSessionVO.from(stored);
    }

    @Override
    public ReadingStatsVO getStats(ZoneId zone) {
        Long userId = currentUserId();
        // read_date is the reader's local calendar day, so "today" must be too.
        ReadingStatsVO stats = sessionMapper.selectSummary(userId, LocalDate.now(zone));
        if (stats == null) {
            return new ReadingStatsVO(0L, 0L, 0L);
        }
        return stats;
    }

    @Override
    public ReadingTotalsVO getTotals(LocalDate startInclusive, LocalDate endInclusive) {
        return sessionMapper.selectTotals(currentUserId(), startInclusive, endInclusive);
    }

    @Override
    public List<DailyReadingVO> getHeatmap(int days, ZoneId zone) {
        if (days < 1 || days > 365) {
            throw new BusinessException("days must be between 1 and 365");
        }
        Long userId = currentUserId();
        LocalDate endDate = LocalDate.now(zone);
        LocalDate startDate = endDate.minusDays(days - 1L);
        return sessionMapper.selectDailyTotals(userId, startDate, endDate);
    }

    @Override
    public ReadingPatternsVO getPatterns(ReviewPeriod period) {
        var start = period.startDate();
        var end = period.endDate();
        var days = new TreeMap<LocalDate, Long>();
        var hours = new TreeMap<Integer, Long>();
        var books = new HashMap<Long, BookTotal>();
        long seconds = 0;
        long sessions = 0;
        for (var row : sessionMapper.selectPatterns(currentUserId(), start, end)) {
            seconds += row.seconds();
            sessions += row.sessions();
            days.merge(row.date(), row.seconds(), Long::sum);
            if (row.hour() != null) {
                hours.merge(row.hour(), row.seconds(), Long::sum);
            }
            books.merge(row.bookId(), new BookTotal(row.bookId(), row.title(), row.seconds()),
                    (a, b) -> new BookTotal(a.bookId(), a.title(), a.totalSeconds() + b.totalSeconds()));
        }
        return new ReadingPatternsVO(start, end, seconds, sessions, days.size(),
                days.entrySet().stream().map(e -> new DailyReadingVO(e.getKey(), e.getValue())).toList(),
                books.values().stream().sorted(Comparator.comparingLong(BookTotal::totalSeconds).reversed()
                        .thenComparingLong(BookTotal::bookId)).toList(),
                hours.entrySet().stream().map(e -> new HourTotal(e.getKey(), e.getValue())).toList());
    }

    private void requireOwnedBook(Long userId, Long bookId) {
        if (bookId == null || bookId <= 0) {
            throw bookNotFound();
        }
        Long count = bookMapper.selectCount(Wrappers.<Book>lambdaQuery()
                .eq(Book::getId, bookId)
                .eq(Book::getUserId, userId));
        if (count == 0) {
            throw bookNotFound();
        }
    }

    private void updateBookStatus(Long userId, Long bookId, BigDecimal progressPercent) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        if (progressPercent.compareTo(FINISHED_THRESHOLD) >= 0) {
            bookMapper.update(null, Wrappers.<Book>lambdaUpdate()
                    .eq(Book::getId, bookId)
                    .eq(Book::getUserId, userId)
                    .set(Book::getReadingStatus, ReadingStatus.FINISHED.name())
                    .set(Book::getUpdatedAt, now));
            return;
        }
        if (progressPercent.compareTo(BigDecimal.ZERO) > 0) {
            bookMapper.update(null, Wrappers.<Book>lambdaUpdate()
                    .eq(Book::getId, bookId)
                    .eq(Book::getUserId, userId)
                    .eq(Book::getReadingStatus, ReadingStatus.UNREAD.name())
                    .set(Book::getReadingStatus, ReadingStatus.READING.name())
                    .set(Book::getUpdatedAt, now));
        }
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }

    private BusinessException bookNotFound() {
        return new BusinessException(404, BOOK_NOT_FOUND_MESSAGE);
    }
}
