package com.readingagent.modules.book.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.common.storage.FileStorageService;
import com.readingagent.modules.book.mapper.BookMapper;
import com.readingagent.modules.book.model.entity.Book;
import com.readingagent.modules.book.model.vo.BookVO;
import com.readingagent.modules.book.service.BookService;
import com.readingagent.modules.book.service.EpubFileValidator;
import com.readingagent.modules.book.service.EpubFileValidator.ValidatedEpub;
import java.io.IOException;
import java.io.InputStream;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class BookServiceImpl implements BookService {
    private static final Logger log = LoggerFactory.getLogger(BookServiceImpl.class);
    private static final String DUPLICATE_BOOK_MESSAGE =
            "\u8be5\u4e66\u7c4d\u5df2\u5728\u4e66\u67b6\u4e2d";

    private final BookMapper bookMapper;
    private final FileStorageService fileStorageService;
    private final EpubFileValidator epubFileValidator;

    public BookServiceImpl(BookMapper bookMapper,
                           FileStorageService fileStorageService,
                           EpubFileValidator epubFileValidator) {
        this.bookMapper = bookMapper;
        this.fileStorageService = fileStorageService;
        this.epubFileValidator = epubFileValidator;
    }

    @Override
    public BookVO uploadBook(MultipartFile file) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }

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
        book.setOriginalFilename(epub.originalFilename());
        book.setObjectKey(objectKey);
        book.setFileHash(epub.fileHash());
        book.setFileSize(epub.fileSize());
        book.setContentType(epub.contentType());
        book.setReadingStatus("UNREAD");
        book.setCreatedAt(now);
        book.setUpdatedAt(now);

        try {
            bookMapper.insert(book);
        } catch (DuplicateKeyException exception) {
            cleanupObject(objectKey);
            throw duplicateBook();
        } catch (RuntimeException exception) {
            cleanupObject(objectKey);
            throw exception;
        }
        if (book.getId() == null) {
            cleanupObject(objectKey);
            throw new IllegalStateException("Book insert did not return an ID");
        }
        return new BookVO(book.getId(), book.getTitle(), book.getOriginalFilename(),
                book.getFileSize(), book.getReadingStatus(), book.getCreatedAt());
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
}
