package com.readingagent.modules.pipeline.indexing;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.book.mapper.BookMapper;
import com.readingagent.modules.book.model.entity.Book;
import com.readingagent.modules.cache.ChapterChunkCache;
import com.readingagent.modules.pipeline.job.entity.ParseJob;
import com.readingagent.modules.pipeline.job.mapper.ParseJobMapper;
import com.readingagent.modules.pipeline.job.model.ParseJobStatus;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ChunkIndexWriter {
    public static final String LEXICAL_ONLY_MODEL = "lexical-only";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final BookMapper bookMapper;
    private final ParseJobMapper jobMapper;
    private final ChapterChunkCache chapterChunkCache;

    public ChunkIndexWriter(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                            BookMapper bookMapper, ParseJobMapper jobMapper) {
        this(jdbcTemplate, objectMapper, bookMapper, jobMapper, Optional.empty());
    }

    @Autowired
    public ChunkIndexWriter(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper,
                            BookMapper bookMapper, ParseJobMapper jobMapper,
                            Optional<ChapterChunkCache> chapterChunkCache) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.bookMapper = bookMapper;
        this.jobMapper = jobMapper;
        this.chapterChunkCache = chapterChunkCache == null ? null : chapterChunkCache.orElse(null);
    }

    @Transactional
    public int replaceChunks(ParseJob job, List<IndexedChunk> chunks,
                             String embeddingModel, String pipelineVersion) {
        Long exists = bookMapper.selectCount(Wrappers.<Book>lambdaQuery()
                .eq(Book::getId, job.getBookId())
                .eq(Book::getUserId, job.getUserId()));
        if (exists == 0) {
            return 0;
        }

        // Fence destructive replacement before the first DELETE. A recovered worker
        // may still be running, but no longer owns this attempt or its output.
        if (jdbcTemplate.queryForList("""
                SELECT id FROM parse_jobs WHERE id=? AND user_id=? AND book_id=?
                  AND status='INDEXING' AND attempt_count=? FOR UPDATE
                """,Long.class,job.getId(),job.getUserId(),job.getBookId(),job.getAttemptCount()).isEmpty()) return 0;
        jdbcTemplate.update("DELETE FROM book_chunks WHERE user_id = ? AND book_id = ?",
                job.getUserId(), job.getBookId());
        List<Object[]> batch = new ArrayList<>(chunks.size());
        for (IndexedChunk indexed : chunks) {
            batch.add(new Object[]{
                    job.getUserId(),
                    job.getBookId(),
                    indexed.chunk().chunkIndex(),
                    indexed.chunk().chapterTitle(),
                    indexed.chunk().sectionRole().name(),
                    toJson(indexed.chunk().anchor()),
                    indexed.chunk().content(),
                    vectorLiteral(indexed.embedding()),
                    embeddingModel
            });
        }
        jdbcTemplate.batchUpdate("""
                INSERT INTO book_chunks (
                    user_id, book_id, chunk_index, chapter_title, section_role, anchor_json,
                    content, embedding, embedding_model
                ) VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), ?, CAST(? AS vector), ?)
                """, batch);

        int updated = jobMapper.update(null, Wrappers.<ParseJob>lambdaUpdate()
                .eq(ParseJob::getId, job.getId())
                .eq(ParseJob::getUserId, job.getUserId())
                .eq(ParseJob::getBookId, job.getBookId())
                .eq(ParseJob::getStatus, ParseJobStatus.INDEXING.name())
                .eq(ParseJob::getAttemptCount,job.getAttemptCount())
                .set(ParseJob::getStatus, ParseJobStatus.READY.name())
                .set(ParseJob::getTotalChunks, chunks.size())
                .set(ParseJob::getEmbeddingModel, embeddingModel)
                .set(ParseJob::getPipelineVersion, pipelineVersion)
                .set(ParseJob::getErrorMessage, null)
                .set(ParseJob::getFinishedAt, OffsetDateTime.now(ZoneOffset.UTC))
                .set(ParseJob::getUpdatedAt, OffsetDateTime.now(ZoneOffset.UTC)));
        if (updated == 0) {
            throw new IllegalStateException("Parse job disappeared before indexing completed");
        }
        if (chapterChunkCache != null) {
            chapterChunkCache.evictBook(job.getUserId(), job.getBookId());
        }
        return chunks.size();
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize source anchor", exception);
        }
    }

    private String vectorLiteral(float[] embedding) {
        if (embedding == null || embedding.length == 0) {
            return null;
        }
        StringBuilder value = new StringBuilder(embedding.length * 12).append('[');
        for (int i = 0; i < embedding.length; i++) {
            if (i > 0) {
                value.append(',');
            }
            value.append(Float.toString(embedding[i]));
        }
        return value.append(']').toString();
    }
}
