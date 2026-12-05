package com.readingagent.modules.book.service.impl;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.common.storage.FileStorageService;
import com.readingagent.modules.book.mapper.BookMapper;
import com.readingagent.modules.book.model.entity.Book;
import com.readingagent.modules.book.service.EpubFileValidator;
import com.readingagent.modules.book.service.EpubFileValidator.ValidatedEpub;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.multipart.MultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BookServiceImplTest {
    private BookMapper bookMapper;
    private FileStorageService storage;
    private EpubFileValidator validator;
    private MultipartFile file;
    private BookServiceImpl service;

    @BeforeEach
    void setUp() throws Exception {
        bookMapper = mock(BookMapper.class);
        storage = mock(FileStorageService.class);
        validator = mock(EpubFileValidator.class);
        file = mock(MultipartFile.class);
        service = new BookServiceImpl(bookMapper, storage, validator);
        UserContext.setUserId(42L);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void uploadsObjectAndPersistsOwnerScopedBook() throws Exception {
        when(validator.validate(file)).thenReturn(validatedEpub());
        when(bookMapper.selectCount(any())).thenReturn(0L);
        when(file.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3}));
        doAnswer(invocation -> {
            Book book = invocation.getArgument(0);
            book.setId(99L);
            return 1;
        }).when(bookMapper).insert(any(Book.class));

        var result = service.uploadBook(file);

        ArgumentCaptor<Book> bookCaptor = ArgumentCaptor.forClass(Book.class);
        verify(bookMapper).insert(bookCaptor.capture());
        Book saved = bookCaptor.getValue();
        assertThat(saved.getUserId()).isEqualTo(42L);
        assertThat(saved.getObjectKey()).startsWith("books/42/").endsWith(".epub");
        assertThat(saved.getFileHash()).isEqualTo("a".repeat(64));
        assertThat(saved.getReadingStatus()).isEqualTo("UNREAD");
        assertThat(result.id()).isEqualTo(99L);
        assertThat(result.title()).isEqualTo("Sample");
        assertThat(result.status()).isEqualTo("UNREAD");
        verify(storage).upload(eq(saved.getObjectKey()), any(InputStream.class), eq(3L),
                eq("application/epub+zip"));
    }

    @Test
    void rejectsDuplicateContentBeforeUpload() {
        when(validator.validate(file)).thenReturn(validatedEpub());
        when(bookMapper.selectCount(any())).thenReturn(1L);

        assertThatThrownBy(() -> service.uploadBook(file))
                .isInstanceOf(BusinessException.class)
                .satisfies(exception -> assertThat(((BusinessException) exception).getCode()).isEqualTo(409));
        verify(storage, never()).upload(any(), any(), anyLong(), any());
    }

    @Test
    void cleansUploadedObjectWhenConcurrentInsertDetectsDuplicate() throws Exception {
        when(validator.validate(file)).thenReturn(validatedEpub());
        when(bookMapper.selectCount(any())).thenReturn(0L);
        when(file.getInputStream()).thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3}));
        when(bookMapper.insert(any(Book.class))).thenThrow(new DuplicateKeyException("duplicate"));

        assertThatThrownBy(() -> service.uploadBook(file))
                .isInstanceOf(BusinessException.class)
                .satisfies(exception -> assertThat(((BusinessException) exception).getCode()).isEqualTo(409));

        ArgumentCaptor<String> objectKey = ArgumentCaptor.forClass(String.class);
        verify(storage).upload(objectKey.capture(), any(InputStream.class), eq(3L),
                eq("application/epub+zip"));
        verify(storage).delete(objectKey.getValue());
    }

    @Test
    void rejectsMissingAuthenticatedUser() {
        UserContext.clear();

        assertThatThrownBy(() -> service.uploadBook(file))
                .isInstanceOf(BusinessException.class)
                .satisfies(exception -> assertThat(((BusinessException) exception).getCode()).isEqualTo(401));
        verify(validator, never()).validate(any());
    }

    private ValidatedEpub validatedEpub() {
        return new ValidatedEpub("Sample.epub", "Sample", "a".repeat(64), 3,
                "application/epub+zip");
    }
}
