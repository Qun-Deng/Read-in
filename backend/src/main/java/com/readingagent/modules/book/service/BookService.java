package com.readingagent.modules.book.service;

import com.readingagent.modules.book.model.vo.BookVO;
import org.springframework.web.multipart.MultipartFile;

public interface BookService {

    BookVO uploadBook(MultipartFile file);
}
