package com.readingagent.modules.pipeline.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.readingagent.common.storage.FileStorageService;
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
import com.readingagent.modules.pipeline.parser.EpubParserService;
import com.readingagent.modules.pipeline.parser.ParsedChunk;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "pipeline.worker.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineProcessor {
    private static final Logger log = LoggerFactory.getLogger(PipelineProcessor.class);
    private static final int MAX_ERROR_LENGTH = 2000;

    private final ParseJobMapper jobMapper;
    private final BookMapper bookMapper;
    private final FileStorageService storage;
    private final EpubParserService parser;
    private final EmbeddingClient embeddingClient;
    private final ChunkIndexWriter indexWriter;
    private final int batchSize;
    private final String pipelineVersion;

    public PipelineProcessor(
            ParseJobMapper jobMapper,
            BookMapper bookMapper,
            FileStorageService storage,
            EpubParserService parser,
            EmbeddingClient embeddingClient,
            ChunkIndexWriter indexWriter,
            @Value("${pipeline.embedding.batch-size}") int batchSize,
            @Value("${pipeline.embedding.pipeline-version}") String pipelineVersion) {
        this.jobMapper = jobMapper;
        this.bookMapper = bookMapper;
        this.storage = storage;
        this.parser = parser;
        this.embeddingClient = embeddingClient;
        this.indexWriter = indexWriter;
        this.batchSize = batchSize;
        this.pipelineVersion = pipelineVersion;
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

        try {
            Book book = ownedBook(job);
            if (book == null) {
                return;
            }
            markStatus(job, ParseJobStatus.PARSING, true);

            List<ParsedChunk> chunks;
            try (StoredObject stored = storage.download(book.getObjectKey())) {
                chunks = parser.parse(stored.stream());
            }
            markStatus(job, ParseJobStatus.INDEXING, false);

            List<IndexedChunk> indexed = embedChunks(chunks);
            int count = indexWriter.replaceChunks(job, indexed,
                    embeddingClient.modelName(), pipelineVersion);
            if (count == 0) {
                log.info("Book {} was deleted before indexing completed", job.getBookId());
            }
        } catch (Exception exception) {
            log.error("Book parse job {} failed", job.getId(), exception);
            markFailed(job, exception);
        }
    }

    private Book ownedBook(ParseJob job) {
        return bookMapper.selectOne(Wrappers.<Book>query()
                .eq("id", job.getBookId())
                .eq("user_id", job.getUserId()));
    }

    private List<IndexedChunk> embedChunks(List<ParsedChunk> chunks) {
        List<IndexedChunk> indexed = new ArrayList<>(chunks.size());
        for (int start = 0; start < chunks.size(); start += batchSize) {
            int end = Math.min(start + batchSize, chunks.size());
            List<ParsedChunk> batch = chunks.subList(start, end);
            List<float[]> vectors = embeddingClient.embed(
                    batch.stream().map(ParsedChunk::content).toList());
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

    private void markStatus(ParseJob job, ParseJobStatus status, boolean incrementAttempt) {
        var update = Wrappers.<ParseJob>update()
                .eq("id", job.getId())
                .eq("user_id", job.getUserId())
                .set("status", status.name())
                .set("updated_at", OffsetDateTime.now(ZoneOffset.UTC));
        if (status == ParseJobStatus.PARSING) {
            update.set("started_at", OffsetDateTime.now(ZoneOffset.UTC));
        }
        if (incrementAttempt) {
            update.setSql("attempt_count = attempt_count + 1");
        }
        if (jobMapper.update(null, update) == 0) {
            throw new IllegalStateException("Parse job disappeared");
        }
    }

    private void markFailed(ParseJob job, Exception exception) {
        String message = exception.getMessage() == null
                ? exception.getClass().getSimpleName() : exception.getMessage();
        if (message.length() > MAX_ERROR_LENGTH) {
            message = message.substring(0, MAX_ERROR_LENGTH);
        }
        try {
            jobMapper.update(null, Wrappers.<ParseJob>update()
                    .eq("id", job.getId())
                    .eq("user_id", job.getUserId())
                    .set("status", ParseJobStatus.FAILED.name())
                    .set("error_message", message)
                    .set("finished_at", OffsetDateTime.now(ZoneOffset.UTC))
                    .set("updated_at", OffsetDateTime.now(ZoneOffset.UTC)));
        } catch (Exception updateException) {
            log.error("Unable to mark parse job {} as failed", job.getId(), updateException);
        }
    }
}
