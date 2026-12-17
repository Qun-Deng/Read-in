package com.readingagent.modules.book.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.result.PageResult;
import com.readingagent.common.security.UserContext;
import com.readingagent.common.storage.FileStorageService;
import com.readingagent.modules.book.mapper.BookMapper;
import com.readingagent.modules.book.model.ReadingStatus;
import com.readingagent.modules.book.model.dto.UpdateBookRequest;
import com.readingagent.modules.book.model.dto.UpdateBookStatusRequest;
import com.readingagent.modules.book.model.entity.Book;
import com.readingagent.modules.book.model.vo.BookDownloadUrlVO;
import com.readingagent.modules.book.model.vo.BookFile;
import com.readingagent.modules.book.model.vo.BookVO;
import com.readingagent.modules.book.service.BookService;
import com.readingagent.modules.book.service.EpubFileValidator;
import com.readingagent.modules.book.service.EpubFileValidator.ValidatedEpub;
import com.readingagent.modules.cache.ChapterChunkCache;
import com.readingagent.modules.cache.GraphVersionCache;
import com.readingagent.modules.pipeline.job.entity.ParseJob;
import com.readingagent.modules.pipeline.job.mapper.ParseJobMapper;
import com.readingagent.modules.pipeline.service.PipelineService;
import java.io.IOException;
import java.io.InputStream;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

@Service
public class BookServiceImpl implements BookService {
    private static final Logger log = LoggerFactory.getLogger(BookServiceImpl.class);
    private static final String DUPLICATE_BOOK_MESSAGE =
            "\u8be5\u4e66\u7c4d\u5df2\u5728\u4e66\u67b6\u4e2d";
    private static final String BOOK_NOT_FOUND_MESSAGE = "\u4e66\u7c4d\u4e0d\u5b58\u5728";
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_KEYWORD_LENGTH = 100;
    private static final int MAX_TITLE_LENGTH = 255;

    private final BookMapper bookMapper;
    private final FileStorageService fileStorageService;
    private final EpubFileValidator epubFileValidator;
    private final PipelineService pipelineService;
    private final ChapterChunkCache chapterChunkCache;
    private final GraphVersionCache graphVersionCache;
    private ParseJobMapper parseJobMapper;
    @Autowired
    private TransactionOperations transactions = TransactionOperations.withoutTransaction();

    @Autowired(required = false)
    public void setParseJobMapper(ParseJobMapper parseJobMapper) {
        this.parseJobMapper = parseJobMapper;
    }

    public BookServiceImpl(BookMapper bookMapper,
                           FileStorageService fileStorageService,
                           EpubFileValidator epubFileValidator,
                           PipelineService pipelineService) {
        this(bookMapper, fileStorageService, epubFileValidator, pipelineService, Optional.empty(), Optional.empty());
    }

    @Autowired
    public BookServiceImpl(BookMapper bookMapper,
                           FileStorageService fileStorageService,
                           EpubFileValidator epubFileValidator,
                           PipelineService pipelineService,
                           Optional<ChapterChunkCache> chapterChunkCache,
                           Optional<GraphVersionCache> graphVersionCache) {
        this.bookMapper = bookMapper;
        this.fileStorageService = fileStorageService;
        this.epubFileValidator = epubFileValidator;
        this.pipelineService = pipelineService;
        this.chapterChunkCache = chapterChunkCache == null ? null : chapterChunkCache.orElse(null);
        this.graphVersionCache = graphVersionCache == null ? null : graphVersionCache.orElse(null);
    }

    @Override
    public BookVO uploadBook(MultipartFile file) {
        Long userId = currentUserId();

        ValidatedEpub epub = epubFileValidator.validate(file);
        Long duplicateCount = bookMapper.selectCount(Wrappers.<Book>lambdaQuery()
                .eq(Book::getUserId, userId)
                .eq(Book::getFileHash, epub.fileHash()));
        if (duplicateCount > 0) {
            throw duplicateBook();
        }

        String objectKey = "books/" + userId + "/" + UUID.randomUUID() + ".epub";
        uploadObject(file, objectKey, epub);

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        Book book = new Book();
        book.setUserId(userId);
        book.setTitle(epub.title());
        book.setAuthor(epub.author());
        book.setOriginalFilename(epub.originalFilename());
        book.setObjectKey(objectKey);
        book.setFileHash(epub.fileHash());
        book.setFileSize(epub.fileSize());
        book.setContentType(epub.contentType());
        book.setReadingStatus(ReadingStatus.UNREAD.name());
        book.setCreatedAt(now);
        book.setUpdatedAt(now);

        // Register cleanup before the first write. Never delete an object on an ambiguous commit.
        var managed = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            transactions.executeWithoutResult(status -> {
                if (TransactionSynchronizationManager.isSynchronizationActive()) {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCompletion(int outcome) {
                            if (outcome == STATUS_ROLLED_BACK) cleanupObject(objectKey);
                        }
                    });
                    managed.set(true);
                }
                bookMapper.insert(book);
                if (book.getId() == null) throw new IllegalStateException("Book insert did not return an ID");
                pipelineService.enqueueBook(userId, book.getId());
            });
        } catch (RuntimeException exception) {
            if (!managed.get()) cleanupObject(objectKey);
            if (exception instanceof DuplicateKeyException) throw duplicateBook();
            throw exception;
        }
        return BookVO.from(book, parseStatusFor(userId, book.getId()));
    }

    @Override
    public PageResult<BookVO> listBooks(int page, int size, String statusValue, String keywordValue) {
        Long userId = currentUserId();
        if (page < 1) {
            throw new BusinessException("page must be at least 1");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new BusinessException("size must be between 1 and 100");
        }
        ReadingStatus status = parseStatus(statusValue);
        String keyword = normalizeKeyword(keywordValue);

        var query = Wrappers.<Book>lambdaQuery()
                .eq(Book::getUserId, userId)
                .eq(status != null, Book::getReadingStatus, status == null ? null : status.name())
                .apply(keyword != null, "title ILIKE {0}", keyword == null ? null : "%" + keyword + "%")
                .orderByDesc(Book::getCreatedAt)
                .orderByDesc(Book::getId);
        Page<Book> result = bookMapper.selectPage(Page.of(page, size), query);
        Map<Long, String> parseStatuses = parseStatuses(
                userId, result.getRecords().stream().map(Book::getId).toList());
        List<BookVO> records = result.getRecords().stream()
                .map(book -> BookVO.from(book, parseStatuses.get(book.getId())))
                .toList();
        return new PageResult<>(records, page, size, result.getTotal(), result.getPages());
    }

    @Override
    public BookVO getBook(Long bookId) {
        Long userId = currentUserId();
        Book book = requireOwnedBook(bookId, userId);
        return BookVO.from(book, parseStatusFor(userId, book.getId()));
    }

    @Override
    public BookVO updateReadingStatus(Long bookId, UpdateBookStatusRequest request) {
        Long userId = currentUserId();
        if (bookId == null || bookId <= 0 || request == null || request.status() == null) {
            throw bookNotFound();
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        int updated = bookMapper.update(null, Wrappers.<Book>lambdaUpdate()
                .eq(Book::getId, bookId)
                .eq(Book::getUserId, userId)
                .set(Book::getReadingStatus, request.status().name())
                .set(Book::getUpdatedAt, now));
        if (updated == 0) {
            throw bookNotFound();
        }
        Book book = bookMapper.selectOne(Wrappers.<Book>lambdaQuery()
                .eq(Book::getId, bookId)
                .eq(Book::getUserId, userId));
        if (book == null) {
            throw bookNotFound();
        }
        return BookVO.from(book, parseStatusFor(userId, book.getId()));
    }

    @Override
    public BookVO renameBook(Long bookId, UpdateBookRequest request) {
        Long userId = currentUserId();
        if (bookId == null || bookId <= 0) {
            throw bookNotFound();
        }
        String normalizedTitle = request == null || request.title() == null ? "" : request.title().trim();
        if (normalizedTitle.isEmpty()) {
            throw new BusinessException("书名不能为空");
        }
        if (normalizedTitle.length() > MAX_TITLE_LENGTH) {
            throw new BusinessException("书名不能超过 255 个字符");
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        int updated = bookMapper.update(null, Wrappers.<Book>lambdaUpdate()
                .eq(Book::getId, bookId)
                .eq(Book::getUserId, userId)
                .set(Book::getTitle, normalizedTitle)
                .set(Book::getUpdatedAt, now));
        if (updated == 0) {
            throw bookNotFound();
        }
        Book book = bookMapper.selectOne(Wrappers.<Book>lambdaQuery()
                .eq(Book::getId, bookId)
                .eq(Book::getUserId, userId));
        if (book == null) {
            throw bookNotFound();
        }
        return BookVO.from(book, parseStatusFor(userId, book.getId()));
    }

    @Override
    public void deleteBook(Long bookId) {
        Long userId = currentUserId();
        if (bookId == null || bookId <= 0) {
            throw bookNotFound();
        }
        Book book = bookMapper.selectOne(Wrappers.<Book>lambdaQuery()
                .eq(Book::getId, bookId)
                .eq(Book::getUserId, userId));
        if (book == null) {
            throw bookNotFound();
        }

        // Delete storage first so a failed database delete leaves a retryable row, not an orphan file.
        fileStorageService.delete(book.getObjectKey());
        int deleted = bookMapper.delete(Wrappers.<Book>lambdaQuery()
                .eq(Book::getId, bookId)
                .eq(Book::getUserId, userId));
        if (deleted == 0) {
            throw bookNotFound();
        }
        if (chapterChunkCache != null) {
            chapterChunkCache.evictBook(userId, bookId);
        }
        if (graphVersionCache != null) {
            graphVersionCache.bump(userId);
        }
    }

    @Override
    public BookDownloadUrlVO getBookDownloadUrl(Long bookId) {
        Long userId = currentUserId();
        if (bookId == null || bookId <= 0) {
            throw bookNotFound();
        }
        Book book = bookMapper.selectOne(Wrappers.<Book>lambdaQuery()
                .eq(Book::getId, bookId)
                .eq(Book::getUserId, userId));
        if (book == null) {
            throw bookNotFound();
        }
        return new BookDownloadUrlVO(
                fileStorageService.createPresignedDownloadUrl(book.getObjectKey()));
    }

    @Override
    public BookFile getBookFile(Long bookId) {
        return getBookFile(bookId, null);
    }

    @Override
    public BookFile getBookFile(Long bookId, String ifNoneMatch) {
        Book book = requireOwnedBook(bookId, currentUserId());
        String etag = formatEtag(book.getFileHash());
        if (matchesIfNoneMatch(ifNoneMatch, etag)) {
            return BookFile.notModified(etag);
        }
        var stored = fileStorageService.download(book.getObjectKey());
        return BookFile.of(stored.stream(), stored.contentLength(), stored.contentType(), etag);
    }

    private String formatEtag(String fileHash) {
        return "\"" + fileHash + "\"";
    }

    private boolean matchesIfNoneMatch(String header, String etag) {
        if (header == null || header.isBlank()) {
            return false;
        }
        for (String part : header.split(",")) {
            String candidate = part.trim();
            if ("*".equals(candidate)) {
                return true;
            }
            if (candidate.startsWith("W/")) {
                candidate = candidate.substring(2).trim();
            }
            if (etag.equals(candidate)) {
                return true;
            }
        }
        return false;
    }

    private Book requireOwnedBook(Long bookId, Long userId) {
        if (bookId == null || bookId <= 0) {
            throw bookNotFound();
        }
        Book book = bookMapper.selectOne(Wrappers.<Book>lambdaQuery()
                .eq(Book::getId, bookId)
                .eq(Book::getUserId, userId));
        if (book == null) {
            throw bookNotFound();
        }
        return book;
    }

    private String parseStatusFor(Long userId, Long bookId) {
        return parseStatuses(userId, List.of(bookId)).get(bookId);
    }

    private Map<Long, String> parseStatuses(Long userId, List<Long> bookIds) {
        if (parseJobMapper == null || bookIds.isEmpty()) {
            return Map.of();
        }
        List<ParseJob> jobs = parseJobMapper.selectList(Wrappers.<ParseJob>lambdaQuery()
                .eq(ParseJob::getUserId, userId)
                .in(ParseJob::getBookId, bookIds)
                .orderByDesc(ParseJob::getId));
        Map<Long, String> statuses = new HashMap<>();
        for (ParseJob job : jobs) {
            if (job.getBookId() != null) {
                statuses.putIfAbsent(job.getBookId(), job.getStatus());
            }
        }
        return statuses;
    }

    private void uploadObject(MultipartFile file, String objectKey, ValidatedEpub epub) {
        try (InputStream input = file.getInputStream()) {
            fileStorageService.upload(objectKey, input, epub.fileSize(), epub.contentType());
        } catch (IOException exception) {
            throw new BusinessException("Unable to read EPUB file");
        } catch (RuntimeException exception) {
            cleanupObject(objectKey);
            throw exception;
        }
    }

    private void cleanupObject(String objectKey) {
        try {
            fileStorageService.delete(objectKey);
        } catch (RuntimeException cleanupException) {
            log.error("Unable to clean up orphan object {}", objectKey, cleanupException);
        }
    }

    private BusinessException duplicateBook() {
        return new BusinessException(409, DUPLICATE_BOOK_MESSAGE);
    }

    private BusinessException bookNotFound() {
        return new BusinessException(404, BOOK_NOT_FOUND_MESSAGE);
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }

    private ReadingStatus parseStatus(String statusValue) {
        if (statusValue == null || statusValue.isBlank()) {
            return null;
        }
        try {
            return ReadingStatus.valueOf(statusValue);
        } catch (IllegalArgumentException exception) {
            throw new BusinessException("status must be UNREAD, READING or FINISHED");
        }
    }

    private String normalizeKeyword(String keywordValue) {
        if (keywordValue == null || keywordValue.isBlank()) {
            return null;
        }
        String keyword = keywordValue.trim();
        if (keyword.length() > MAX_KEYWORD_LENGTH) {
            throw new BusinessException("keyword must not exceed 100 characters");
        }
        return keyword;
    }
}
