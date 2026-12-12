package com.readingagent.modules.pipeline.service;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.readingagent.common.storage.FileStorageService;
import com.readingagent.common.storage.StorageException;
import com.readingagent.common.storage.StorageObjectNotFoundException;
import com.readingagent.common.storage.StoredObject;
import com.readingagent.modules.book.mapper.BookMapper;
import com.readingagent.modules.book.model.entity.Book;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.pipeline.indexing.ChunkIndexWriter;
import com.readingagent.modules.pipeline.job.entity.ParseJob;
import com.readingagent.modules.pipeline.job.mapper.ParseJobMapper;
import com.readingagent.modules.pipeline.job.model.ParseJobStatus;
import com.readingagent.modules.pipeline.messaging.BookParseMessage;
import com.readingagent.modules.pipeline.parser.EpubParseException;
import com.readingagent.modules.pipeline.parser.EpubParserService;
import com.readingagent.modules.pipeline.parser.ParsedChunk;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import java.io.ByteArrayInputStream;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.retry.context.RetryContextSupport;
import org.springframework.retry.support.RetrySynchronizationManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PipelineProcessorTest {
    private ParseJobMapper jobMapper;
    private BookMapper bookMapper;
    private FileStorageService storage;
    private EpubParserService parser;
    private EmbeddingClient embeddingClient;
    private ChunkIndexWriter indexWriter;
    private PipelineProcessor processor;
    private ParseJob job;
    private Book book;

    @BeforeEach
    void setUp() {
        jobMapper = mock(ParseJobMapper.class);
        bookMapper = mock(BookMapper.class);
        storage = mock(FileStorageService.class);
        parser = mock(EpubParserService.class);
        embeddingClient = mock(EmbeddingClient.class);
        indexWriter = mock(ChunkIndexWriter.class);
        processor = new PipelineProcessor(jobMapper, bookMapper, storage, parser,
                embeddingClient, indexWriter, 20, "v1");

        job = new ParseJob();
        job.setId(30L);
        job.setBookId(10L);
        job.setUserId(20L);
        job.setStatus(ParseJobStatus.PENDING.name());

        book = new Book();
        book.setId(10L);
        book.setUserId(20L);
        book.setObjectKey("books/20/book.epub");
    }

    @Test
    void processesPendingJobAndWritesValidatedEmbeddings() throws Exception {
        when(jobMapper.selectById(30L)).thenReturn(job);
        when(jobMapper.update(isNull(), any())).thenReturn(1);
        when(bookMapper.selectOne(any())).thenReturn(book);
        when(storage.download(book.getObjectKey()))
                .thenReturn(new StoredObject(new ByteArrayInputStream(new byte[]{1}), 1, "application/epub+zip"));
        List<ParsedChunk> chunks = List.of(
                chunk(0, "first"), chunk(1, "second"));
        when(parser.parse(any())).thenReturn(chunks);
        when(embeddingClient.embed(List.of("first", "second")))
                .thenReturn(List.of(new float[1536], new float[1536]));
        when(embeddingClient.modelName()).thenReturn("test-model");
        when(embeddingClient.dimensions()).thenReturn(1536);

        processor.process(new BookParseMessage(10L, 20L, 30L));

        verify(indexWriter).replaceChunks(eq(job), any(), eq("test-model"), eq("v1"));
    }

    @Test
    void fallsBackToLexicalOnlyIndexingWhenEmbeddingIsUnavailable() throws Exception {
        when(jobMapper.selectById(30L)).thenReturn(job);
        when(jobMapper.update(isNull(), any())).thenReturn(1);
        when(bookMapper.selectOne(any())).thenReturn(book);
        when(storage.download(book.getObjectKey()))
                .thenReturn(new StoredObject(new ByteArrayInputStream(new byte[]{1}), 1, "application/epub+zip"));
        List<ParsedChunk> chunks = List.of(chunk(0, "first"), chunk(1, "second"));
        when(parser.parse(any())).thenReturn(chunks);
        when(embeddingClient.embed(List.of("first", "second")))
                .thenThrow(new RuntimeException("HTTP 404 - not_found_error"));

        processor.process(new BookParseMessage(10L, 20L, 30L));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<com.readingagent.modules.pipeline.indexing.IndexedChunk>> captor =
                ArgumentCaptor.forClass(List.class);
        verify(indexWriter).replaceChunks(eq(job), captor.capture(), eq(ChunkIndexWriter.LEXICAL_ONLY_MODEL), eq("v1"));
        assertThat(captor.getValue()).hasSize(2);
        assertThat(captor.getValue()).allSatisfy(item -> assertThat(item.embedding()).isNull());
    }

    @Test
    void discardsJobWhenBookWasDeleted() {
        when(jobMapper.selectById(30L)).thenReturn(job);
        when(bookMapper.selectOne(any())).thenReturn(null);

        processor.process(new BookParseMessage(10L, 20L, 30L));

        verify(storage, never()).download(any());
        verify(indexWriter, never()).replaceChunks(any(), any(), any(), any());
    }

    @Test
    void ignoresAlreadyReadyJob() {
        job.setStatus(ParseJobStatus.READY.name());
        when(jobMapper.selectById(30L)).thenReturn(job);

        processor.process(new BookParseMessage(10L, 20L, 30L));

        verify(bookMapper, never()).selectOne(any());
        verify(storage, never()).download(any());
    }

    @Test
    void marksJobFailedWhenParserFails() throws Exception {
        when(jobMapper.selectById(30L)).thenReturn(job);
        when(jobMapper.update(isNull(), any())).thenReturn(1);
        when(bookMapper.selectOne(any())).thenReturn(book);
        when(storage.download(book.getObjectKey()))
                .thenReturn(new StoredObject(new ByteArrayInputStream(new byte[]{1}), 1, "application/epub+zip"));
        when(parser.parse(any())).thenThrow(new EpubParseException("invalid EPUB"));

        processor.process(new BookParseMessage(10L, 20L, 30L));

        verify(jobMapper, atLeast(2)).update(isNull(), any());
        verify(indexWriter, never()).replaceChunks(any(), any(), any(), any());
    }

    @Test
    void skipsWhenAtomicCasClaimFails() {
        when(jobMapper.selectById(30L)).thenReturn(job);
        when(bookMapper.selectOne(any())).thenReturn(book);
        when(jobMapper.update(isNull(), any())).thenReturn(0);

        processor.process(new BookParseMessage(10L, 20L, 30L));

        verify(storage, never()).download(any());
        verify(parser, never()).parse(any());
        verify(indexWriter, never()).replaceChunks(any(), any(), any(), any());
    }

    @Test
    void marksJobFailedWithoutRethrowingWhenStorageObjectIsMissing() {
        when(jobMapper.selectById(30L)).thenReturn(job);
        when(jobMapper.update(isNull(), any())).thenReturn(1);
        when(bookMapper.selectOne(any())).thenReturn(book);
        when(storage.download(book.getObjectKey()))
                .thenThrow(new StorageObjectNotFoundException("books/20/book.epub", null));

        processor.process(new BookParseMessage(10L, 20L, 30L));

        verify(jobMapper, atLeast(2)).update(isNull(), any());
        verify(indexWriter, never()).replaceChunks(any(), any(), any(), any());
    }

    @Test
    void resetsJobToPendingAndRethrowsTransientFailureWhileRetriesRemain() {
        when(jobMapper.selectById(30L)).thenReturn(job);
        when(jobMapper.update(isNull(), any())).thenReturn(1);
        when(bookMapper.selectOne(any())).thenReturn(book);
        when(storage.download(book.getObjectKey()))
                .thenThrow(new StorageException("S3 temporarily unavailable", new RuntimeException()));

        TestRetryContext context = new TestRetryContext(0);
        RetrySynchronizationManager.register(context);
        try {
            assertThatThrownBy(() -> processor.process(new BookParseMessage(10L, 20L, 30L)))
                    .isInstanceOf(StorageException.class);
        } finally {
            RetrySynchronizationManager.clear();
        }

        @SuppressWarnings("unchecked")
        ArgumentCaptor<UpdateWrapper<ParseJob>> captor = ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(jobMapper, atLeast(2)).update(isNull(), captor.capture());
        assertThat(captor.getValue().getParamNameValuePairs().values()).contains(ParseJobStatus.PENDING.name());
        verify(indexWriter, never()).replaceChunks(any(), any(), any(), any());
    }

    @Test
    void marksJobFailedAndRethrowsTransientFailureOnFinalAttempt() {
        when(jobMapper.selectById(30L)).thenReturn(job);
        when(jobMapper.update(isNull(), any())).thenReturn(1);
        when(bookMapper.selectOne(any())).thenReturn(book);
        when(storage.download(book.getObjectKey()))
                .thenThrow(new StorageException("S3 outage", new RuntimeException()));

        TestRetryContext context = new TestRetryContext(2);
        RetrySynchronizationManager.register(context);
        try {
            assertThatThrownBy(() -> processor.process(new BookParseMessage(10L, 20L, 30L)))
                    .isInstanceOf(StorageException.class);
        } finally {
            RetrySynchronizationManager.clear();
        }

        @SuppressWarnings("unchecked")
        ArgumentCaptor<UpdateWrapper<ParseJob>> captor = ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(jobMapper, atLeast(2)).update(isNull(), captor.capture());
        assertThat(captor.getValue().getParamNameValuePairs().values()).contains(ParseJobStatus.FAILED.name());
        verify(indexWriter, never()).replaceChunks(any(), any(), any(), any());
    }

    private ParsedChunk chunk(int index, String text) {
        SourceAnchor anchor = new SourceAnchor("Chapter", 1, index, text);
        return new ParsedChunk(index, "Chapter", text, anchor);
    }

    private static final class TestRetryContext extends RetryContextSupport {
        TestRetryContext(int retryCount) {
            super(null);
            for (int i = 0; i < retryCount; i++) {
                registerThrowable(new RuntimeException("attempt " + i));
            }
        }
    }
}
