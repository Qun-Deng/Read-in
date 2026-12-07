package com.readingagent.modules.book.model.vo;

import com.readingagent.modules.book.model.entity.Book;
import java.time.OffsetDateTime;

public record BookVO(
        Long id,
        String title,
        String author,
        String fileName,
        Long fileSize,
        String status,
        OffsetDateTime createdAt) {

    public static BookVO from(Book book) {
        return new BookVO(book.getId(), book.getTitle(), book.getAuthor(), book.getOriginalFilename(),
                book.getFileSize(), book.getReadingStatus(), book.getCreatedAt());
    }
}
