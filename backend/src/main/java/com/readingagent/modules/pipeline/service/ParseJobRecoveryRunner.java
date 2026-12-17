package com.readingagent.modules.pipeline.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.readingagent.modules.pipeline.job.entity.ParseJob;
import com.readingagent.modules.pipeline.job.mapper.ParseJobMapper;
import com.readingagent.modules.pipeline.job.model.ParseJobStatus;
import com.readingagent.modules.pipeline.messaging.BookParseMessage;
import com.readingagent.modules.pipeline.messaging.BookParseProducer;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Recovers stale PENDING jobs (e.g. lost RabbitMQ messages before broker startup) and
 * crashed PARSING/INDEXING jobs so uploaded books never remain permanently stuck.
 */
@Component
@ConditionalOnProperty(name = "pipeline.worker.enabled", havingValue = "true", matchIfMissing = true)
public class ParseJobRecoveryRunner {
    private static final Logger log = LoggerFactory.getLogger(ParseJobRecoveryRunner.class);

    private final ParseJobMapper jobMapper;
    private final BookParseProducer producer;
    private final long pendingStaleMinutes;
    private final long activeStaleMinutes;
    private final int batchLimit;
    private final boolean recoveryEnabled;

    public ParseJobRecoveryRunner(
            ParseJobMapper jobMapper,
            BookParseProducer producer,
            @Value("${pipeline.recovery.enabled:true}") boolean recoveryEnabled,
            @Value("${pipeline.recovery.pending-stale-minutes:2}") long pendingStaleMinutes,
            @Value("${pipeline.recovery.active-stale-minutes:10}") long activeStaleMinutes,
            @Value("${pipeline.recovery.batch-limit:50}") int batchLimit) {
        this.jobMapper = jobMapper;
        this.producer = producer;
        this.recoveryEnabled = recoveryEnabled;
        this.pendingStaleMinutes = Math.max(1, pendingStaleMinutes);
        this.activeStaleMinutes = Math.max(2, activeStaleMinutes);
        this.batchLimit = Math.max(1, batchLimit);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartup() {
        recoverStaleJobs();
    }

    @Scheduled(
            fixedDelayString = "${pipeline.recovery.interval-ms:60000}",
            initialDelayString = "${pipeline.recovery.initial-delay-ms:60000}")
    public void recoverPeriodically() {
        recoverStaleJobs();
    }

    public int recoverStaleJobs() {
        if (!recoveryEnabled) {
            return 0;
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        OffsetDateTime pendingCutoff = now.minusMinutes(pendingStaleMinutes);
        OffsetDateTime activeCutoff = now.minusMinutes(activeStaleMinutes);

        List<ParseJob> staleJobs = jobMapper.selectList(Wrappers.<ParseJob>lambdaQuery()
                .and(wrapper -> wrapper
                        .and(pending -> pending
                                .eq(ParseJob::getStatus, ParseJobStatus.PENDING.name())
                                .lt(ParseJob::getUpdatedAt, pendingCutoff))
                        .or(active -> active
                                .in(ParseJob::getStatus,
                                        ParseJobStatus.PARSING.name(),
                                        ParseJobStatus.INDEXING.name())
                                .lt(ParseJob::getUpdatedAt, activeCutoff)))
                .orderByAsc(ParseJob::getUpdatedAt)
                .last("LIMIT " + batchLimit));

        int republished = 0;
        for (ParseJob job : staleJobs) {
            try {
                int claimed = jobMapper.update(null, Wrappers.<ParseJob>lambdaUpdate()
                        .eq(ParseJob::getId, job.getId())
                        .eq(ParseJob::getUserId,job.getUserId())
                        .eq(ParseJob::getAttemptCount,job.getAttemptCount())
                        .eq(ParseJob::getStatus, job.getStatus())
                        .lt(ParseJob::getUpdatedAt,
                                ParseJobStatus.PENDING.name().equals(job.getStatus()) ? pendingCutoff : activeCutoff)
                        .set(ParseJob::getStatus, ParseJobStatus.PENDING.name())
                        .set(ParseJob::getUpdatedAt, now));
                if (claimed == 0) {
                    continue;
                }
                producer.publish(new BookParseMessage(job.getBookId(), job.getUserId(), job.getId()));
                republished++;
            } catch (RuntimeException exception) {
                log.warn("Unable to republish stale parse job {} for book {}: {}",
                        job.getId(), job.getBookId(), exception.getMessage());
            }
        }
        if (republished > 0) {
            log.info("Republished {} stale book parse jobs", republished);
        }
        return republished;
    }
}
