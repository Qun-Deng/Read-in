package com.readingagent.modules.pipeline.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.book.mapper.BookMapper;
import com.readingagent.modules.book.model.entity.Book;
import com.readingagent.modules.pipeline.job.entity.ParseJob;
import com.readingagent.modules.pipeline.job.mapper.ParseJobMapper;
import com.readingagent.modules.pipeline.job.model.ParseJobStatus;
import com.readingagent.modules.pipeline.job.model.ParseJobVO;
import com.readingagent.modules.pipeline.messaging.BookParseMessage;
import com.readingagent.modules.pipeline.messaging.BookParseProducer;
import com.readingagent.modules.pipeline.service.PipelineService;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class PipelineServiceImpl implements PipelineService {
    private static final Logger log = LoggerFactory.getLogger(PipelineServiceImpl.class);
    private static final String BOOK_NOT_FOUND_MESSAGE = "\u4e66\u7c4d\u4e0d\u5b58\u5728";
    private static final String JOB_NOT_FOUND_MESSAGE = "Parse job not found";
    private static final String RETRY_NOT_ALLOWED_MESSAGE = "Only failed parse jobs can be retried";
    private static final long STALE_RETRY_MINUTES = 2;

    private final ParseJobMapper jobMapper;
    private final BookMapper bookMapper;
    private final BookParseProducer producer;

    public PipelineServiceImpl(ParseJobMapper jobMapper, BookMapper bookMapper,
                               BookParseProducer producer) {
        this.jobMapper = jobMapper;
        this.bookMapper = bookMapper;
        this.producer = producer;
    }

    @Override
    public ParseJobVO enqueueBook(Long userId, Long bookId) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        ParseJob job = new ParseJob();
        job.setUserId(userId);
        job.setBookId(bookId);
        job.setStatus(ParseJobStatus.PENDING.name());
        job.setTotalChunks(0);
        job.setAttemptCount(0);
        job.setCreatedAt(now);
        job.setUpdatedAt(now);
        jobMapper.insert(job);

        try {
            producer.publish(new BookParseMessage(bookId, userId, job.getId()));
        } catch (RuntimeException exception) {
            log.error("Unable to publish parse job {}", job.getId(), exception);
            job.setStatus(ParseJobStatus.FAILED.name());
            job.setErrorMessage("Unable to queue parse job");
            jobMapper.update(null, Wrappers.<ParseJob>lambdaUpdate()
                    .eq(ParseJob::getId, job.getId())
                    .set(ParseJob::getStatus, ParseJobStatus.FAILED.name())
                    .set(ParseJob::getErrorMessage, job.getErrorMessage())
                    .set(ParseJob::getUpdatedAt, now));
        }
        return ParseJobVO.from(job);
    }

    @Override
    public ParseJobVO getStatus(Long bookId) {
        Long userId = currentUserId();
        requireOwnedBook(userId, bookId);
        ParseJob job = findJob(userId, bookId);
        if (job == null) {
            throw new BusinessException(404, JOB_NOT_FOUND_MESSAGE);
        }
        return ParseJobVO.from(job);
    }

    @Override
    public ParseJobVO retry(Long bookId) {
        Long userId = currentUserId();
        requireOwnedBook(userId, bookId);

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        OffsetDateTime staleCutoff = now.minusMinutes(STALE_RETRY_MINUTES);
        int updated = jobMapper.update(null, Wrappers.<ParseJob>lambdaUpdate()
                .eq(ParseJob::getBookId, bookId)
                .eq(ParseJob::getUserId, userId)
                .and(wrapper -> wrapper
                        .eq(ParseJob::getStatus, ParseJobStatus.FAILED.name())
                        .or(stale -> stale
                                .in(ParseJob::getStatus,
                                        ParseJobStatus.PENDING.name(),
                                        ParseJobStatus.PARSING.name(),
                                        ParseJobStatus.INDEXING.name())
                                .lt(ParseJob::getUpdatedAt, staleCutoff)))
                .set(ParseJob::getStatus, ParseJobStatus.PENDING.name())
                .set(ParseJob::getTotalChunks, 0)
                .set(ParseJob::getErrorMessage, null)
                .set(ParseJob::getStartedAt, null)
                .set(ParseJob::getFinishedAt, null)
                .set(ParseJob::getUpdatedAt, now));
        if (updated == 0) {
            if (findJob(userId, bookId) == null) {
                throw new BusinessException(404, JOB_NOT_FOUND_MESSAGE);
            }
            throw new BusinessException(409, RETRY_NOT_ALLOWED_MESSAGE);
        }

        ParseJob job = findJob(userId, bookId);
        if (job == null) {
            throw new BusinessException(404, JOB_NOT_FOUND_MESSAGE);
        }
        try {
            producer.publish(new BookParseMessage(bookId, userId, job.getId()));
        } catch (RuntimeException exception) {
            log.error("Unable to republish parse job {}", job.getId(), exception);
            job.setStatus(ParseJobStatus.FAILED.name());
            job.setErrorMessage("Unable to queue parse job");
            jobMapper.update(null, Wrappers.<ParseJob>lambdaUpdate()
                    .eq(ParseJob::getId, job.getId())
                    .eq(ParseJob::getUserId, userId)
                    .set(ParseJob::getStatus, ParseJobStatus.FAILED.name())
                    .set(ParseJob::getErrorMessage, job.getErrorMessage())
                    .set(ParseJob::getUpdatedAt, now));
        }
        return ParseJobVO.from(job);
    }

    private void requireOwnedBook(Long userId, Long bookId) {
        Long count = bookMapper.selectCount(Wrappers.<Book>lambdaQuery()
                .eq(Book::getId, bookId)
                .eq(Book::getUserId, userId));
        if (count == 0) {
            throw new BusinessException(404, BOOK_NOT_FOUND_MESSAGE);
        }
    }

    private ParseJob findJob(Long userId, Long bookId) {
        return jobMapper.selectOne(Wrappers.<ParseJob>lambdaQuery()
                .eq(ParseJob::getBookId, bookId)
                .eq(ParseJob::getUserId, userId));
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }
}
