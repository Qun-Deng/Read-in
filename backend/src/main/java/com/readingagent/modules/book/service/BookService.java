package com.readingagent.modules.book.service;

import com.readingagent.common.result.PageResult;
import com.readingagent.modules.book.model.dto.UpdateBookStatusRequest;
import com.readingagent.modules.book.model.vo.BookDownloadUrlVO;
import com.readingagent.modules.book.model.vo.BookFile;
import com.readingagent.modules.book.model.vo.BookVO;
import org.springframework.web.multipart.MultipartFile;

public interface BookService {

    BookVO uploadBook(MultipartFile file);

    PageResult<BookVO> listBooks(int page, int size, String status, String keyword);

    BookVO getBook(Long bookId);

    BookVO updateReadingStatus(Long bookId, UpdateBookStatusRequest request);

    void deleteBook(Long bookId);

    BookDownloadUrlVO getBookDownloadUrl(Long bookId);

    BookFile getBookFile(Long bookId);

    BookFile getBookFile(Long bookId, String ifNoneMatch);
}
