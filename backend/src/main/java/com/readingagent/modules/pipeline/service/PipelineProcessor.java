package com.readingagent.modules.pipeline.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.readingagent.common.storage.FileStorageService;
import com.readingagent.common.storage.StorageObjectNotFoundException;
import com.readingagent.common.storage.StoredObject;
import com.readingagent.modules.book.mapper.BookMapper;
import com.readingagent.modules.book.model.entity.Book;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.pipeline.indexing.ChunkIndexWriter;
import com.readingagent.modules.pipeline.indexing.IndexedChunk;
import com.readingagent.modules.pipeline.job.entity.ParseJob;
import com.readingagent.modules.pipeline.job.mapper.ParseJobMapper;
import com.readingagent.modules.pipeline.job.model.ParseJobStatus;
import com.readingagent.modules.pipeline.messaging.BookParseMessage;
import com.readingagent.modules.pipeline.parser.EpubParseException;
import com.readingagent.modules.pipeline.parser.EpubParserService;
import com.readingagent.modules.pipeline.parser.ParsedChunk;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.retry.RetryContext;
import org.springframework.retry.support.RetrySynchronizationManager;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "pipeline.worker.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineProcessor {
    private static final Logger log = LoggerFactory.getLogger(PipelineProcessor.class);
    private static final int MAX_ERROR_LENGTH = 2000;
    private static final int DEFAULT_MAX_ATTEMPTS = 3;

    private final ParseJobMapper jobMapper;
    private final BookMapper bookMapper;
    private final FileStorageService storage;
    private final EpubParserService parser;
    private final EmbeddingClient embeddingClient;
    private final ChunkIndexWriter indexWriter;
    private final int batchSize;
    private final String pipelineVersion;
    private final int maxAttempts;
    private final java.util.Set<ParseJob> active = java.util.concurrent.ConcurrentHashMap.newKeySet();

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=20000,scheduler="leaseScheduler")
    public void renewJobs() {
        for (ParseJob job:active) {
            jobMapper.update(null, ownedAttempt(job).setSql("updated_at = clock_timestamp()"));
        }
    }

    private com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ParseJob> ownedAttempt(ParseJob job) {
        return Wrappers.<ParseJob>update().eq("id",job.getId()).eq("user_id",job.getUserId())
                .eq("attempt_count",job.getAttemptCount()).in("status","PARSING","INDEXING");
    }

    public PipelineProcessor(
            ParseJobMapper jobMapper,
            BookMapper bookMapper,
            FileStorageService storage,
            EpubParserService parser,
            EmbeddingClient embeddingClient,
            ChunkIndexWriter indexWriter,
            int batchSize,
            String pipelineVersion) {
        this(jobMapper, bookMapper, storage, parser, embeddingClient, indexWriter,
                batchSize, pipelineVersion, DEFAULT_MAX_ATTEMPTS);
    }

    @Autowired
    public PipelineProcessor(
            ParseJobMapper jobMapper,
            BookMapper bookMapper,
            FileStorageService storage,
            EpubParserService parser,
            EmbeddingClient embeddingClient,
            ChunkIndexWriter indexWriter,
            @Value("${pipeline.embedding.batch-size}") int batchSize,
            @Value("${pipeline.embedding.pipeline-version}") String pipelineVersion,
            @Value("${spring.rabbitmq.listener.simple.retry.max-attempts:3}") int maxAttempts) {
        this.jobMapper = jobMapper;
        this.bookMapper = bookMapper;
        this.storage = storage;
        this.parser = parser;
        this.embeddingClient = embeddingClient;
        this.indexWriter = indexWriter;
        this.batchSize = batchSize;
        this.pipelineVersion = pipelineVersion;
        this.maxAttempts = Math.max(1, maxAttempts);
    }

    public void process(BookParseMessage message) {
        ParseJob job = jobMapper.selectById(message.jobId());
        if (job == null || !job.getBookId().equals(message.bookId())
                || !job.getUserId().equals(message.userId())) {
            log.warn("Discarding parse message for missing or mismatched job {}", message.jobId());
            return;
        }
        if (ParseJobStatus.READY.name().equals(job.getStatus())) {
            return;
        }

        Book book = ownedBook(job);
        if (book == null) {
            return;
        }
        if (!claimForParsing(job)) {
            log.info("Skipping parse job {} because it is no longer PENDING", job.getId());
            return;
        }

        active.add(job);
        try {
            List<ParsedChunk> chunks;
            try (StoredObject stored = storage.download(book.getObjectKey())) {
                chunks = parser.parse(stored.stream());
            }
            markIndexing(job);

            List<IndexedChunk> indexed;
            String resolvedEmbeddingModel;
            try {
                indexed = com.readingagent.common.security.UserContext.callAs(job.getUserId(),
                        () -> embedChunks(chunks, book.getTitle()));
                resolvedEmbeddingModel = embeddingClient.modelName();
            } catch (RuntimeException embeddingFailure) {
                log.warn("Embedding unavailable for book {} (job {}); indexing {} chunks in lexical-only mode: {}",
                        job.getBookId(), job.getId(), chunks.size(), truncateError(embeddingFailure));
                indexed = chunks.stream()
                        .map(chunk -> new IndexedChunk(chunk, null))
                        .toList();
                resolvedEmbeddingModel = ChunkIndexWriter.LEXICAL_ONLY_MODEL;
            }
            int count = indexWriter.replaceChunks(job, indexed,
                    resolvedEmbeddingModel, pipelineVersion);
            if (count == 0) {
                log.info("Book {} was deleted or indexing ownership changed", job.getBookId());
            }
        } catch (Exception exception) {
            if (isPermanentFailure(exception)) {
                log.error("Book parse job {} failed permanently", job.getId(), exception);
                markFailed(job, exception);
                return;
            }
            if (hasRemainingRetries()) {
                log.warn("Book parse job {} hit a transient failure and will be retried", job.getId(), exception);
                markPendingForRetry(job, exception);
            } else {
                log.error("Book parse job {} exhausted retries and failed", job.getId(), exception);
                markFailed(job, exception);
            }
            rethrow(exception);
        } finally {
            active.remove(job);
        }
    }

    private Book ownedBook(ParseJob job) {
        return bookMapper.selectOne(Wrappers.<Book>query()
                .eq("id", job.getBookId())
                .eq("user_id", job.getUserId()));
    }

    private List<IndexedChunk> embedChunks(List<ParsedChunk> chunks, String bookTitle) {
        List<IndexedChunk> indexed = new ArrayList<>(chunks.size());
        for (int start = 0; start < chunks.size(); start += batchSize) {
            int end = Math.min(start + batchSize, chunks.size());
            List<ParsedChunk> batch = chunks.subList(start, end);
            List<float[]> vectors = embeddingClient.embed(
                    batch.stream().map(chunk -> chunk.embeddingText(bookTitle)).toList());
            if (vectors.size() != batch.size()) {
                throw new IllegalStateException("Embedding response count does not match batch size");
            }
            for (int i = 0; i < batch.size(); i++) {
                if (vectors.get(i).length != embeddingClient.dimensions()) {
                    throw new IllegalStateException("Embedding dimensions do not match fixed vector size");
                }
                indexed.add(new IndexedChunk(batch.get(i), vectors.get(i)));
            }
        }
        return indexed;
    }

    private boolean claimForParsing(ParseJob job) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        int generation=job.getAttemptCount()==null?0:job.getAttemptCount();
        boolean won=jobMapper.update(null, Wrappers.<ParseJob>update()
                .eq("id", job.getId())
                .eq("user_id", job.getUserId())
                .eq("attempt_count",generation)
                .eq("status", ParseJobStatus.PENDING.name())
                .set("status", ParseJobStatus.PARSING.name())
                .set("started_at", now)
                .set("updated_at", now)
                .setSql("attempt_count = attempt_count + 1")) > 0;
        if (won) job.setAttemptCount(generation+1);
        return won;
    }

    private void markIndexing(ParseJob job) {
        int updated = jobMapper.update(null, Wrappers.<ParseJob>update()
                .eq("id", job.getId())
                .eq("user_id", job.getUserId())
                .eq("attempt_count",job.getAttemptCount())
                .eq("status", ParseJobStatus.PARSING.name())
                .set("status", ParseJobStatus.INDEXING.name())
                .set("updated_at", OffsetDateTime.now(ZoneOffset.UTC)));
        if (updated == 0) {
            throw new IllegalStateException("Parse job disappeared");
        }
    }

    private boolean isPermanentFailure(Exception exception) {
        return exception instanceof EpubParseException
                || exception instanceof StorageObjectNotFoundException
                || exception instanceof IllegalArgumentException;
    }

    private boolean hasRemainingRetries() {
        RetryContext retryContext = RetrySynchronizationManager.getContext();
        return retryContext != null && retryContext.getRetryCount() + 1 < maxAttempts;
    }

    private void markPendingForRetry(ParseJob job, Exception exception) {
        try {
            jobMapper.update(null, ownedAttempt(job)
                    .set("status", ParseJobStatus.PENDING.name())
                    .set("error_message", truncateError(exception))
                    .set("updated_at", OffsetDateTime.now(ZoneOffset.UTC)));
        } catch (Exception updateException) {
            log.error("Unable to reset parse job {} to PENDING for retry", job.getId(), updateException);
        }
    }

    private void markFailed(ParseJob job, Exception exception) {
        try {
            jobMapper.update(null, ownedAttempt(job)
                    .set("status", ParseJobStatus.FAILED.name())
                    .set("error_message", truncateError(exception))
                    .set("finished_at", OffsetDateTime.now(ZoneOffset.UTC))
                    .set("updated_at", OffsetDateTime.now(ZoneOffset.UTC)));
        } catch (Exception updateException) {
            log.error("Unable to mark parse job {} as failed", job.getId(), updateException);
        }
    }

    private String truncateError(Exception exception) {
        String message = exception.getMessage() == null
                ? exception.getClass().getSimpleName() : exception.getMessage();
        return message.length() > MAX_ERROR_LENGTH ? message.substring(0, MAX_ERROR_LENGTH) : message;
    }

    private void rethrow(Exception exception) {
        if (exception instanceof RuntimeException runtime) {
            throw runtime;
        }
        throw new IllegalStateException("Transient book parse failure", exception);
    }
}
