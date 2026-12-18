package com.readingagent.modules.book.controller;

import com.readingagent.common.result.Result;
import com.readingagent.common.security.AiRateLimiter;
import com.readingagent.common.result.PageResult;
import com.readingagent.modules.book.model.dto.UpdateBookRequest;
import com.readingagent.modules.book.model.dto.UpdateBookStatusRequest;
import com.readingagent.modules.book.model.vo.BookDownloadUrlVO;
import com.readingagent.modules.book.model.vo.BookVO;
import com.readingagent.modules.book.service.BookService;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/books")
public class BookController {
    private final BookService bookService;
    private final AiRateLimiter rateLimiter;

    public BookController(BookService bookService, AiRateLimiter rateLimiter) {
        this.bookService = bookService;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<BookVO> upload(@RequestPart("file") MultipartFile file) {
        rateLimiter.checkCurrentUserRequest();
        return Result.success(bookService.uploadBook(file));
    }

    @GetMapping
    public Result<PageResult<BookVO>> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword) {
        return Result.success(bookService.listBooks(page, size, status, keyword));
    }

    @GetMapping("/{id}")
    public Result<BookVO> get(@PathVariable Long id) {
        return Result.success(bookService.getBook(id));
    }

    @PatchMapping("/{id}")
    public Result<BookVO> rename(
            @PathVariable Long id,
            @Valid @RequestBody UpdateBookRequest request) {
        return Result.success(bookService.renameBook(id, request));
    }

    @PatchMapping("/{id}/status")
    public Result<BookVO> updateStatus(
            @PathVariable Long id,
            @Valid @RequestBody UpdateBookStatusRequest request) {
        return Result.success(bookService.updateReadingStatus(id, request));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        bookService.deleteBook(id);
        return Result.success();
    }

    @GetMapping("/{id}/url")
    public Result<BookDownloadUrlVO> downloadUrl(@PathVariable Long id) {
        return Result.success(bookService.getBookDownloadUrl(id));
    }

    @GetMapping("/{id}/file")
    public ResponseEntity<StreamingResponseBody> file(
            @PathVariable Long id,
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        var file = bookService.getBookFile(id, ifNoneMatch);
        if (file.notModified()) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .eTag(file.etag())
                    .header(HttpHeaders.CACHE_CONTROL, "private, no-cache")
                    .build();
        }
        StreamingResponseBody body = output -> {
            try (file) {
                file.content().transferTo(output);
            }
        };
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.contentType()))
                .contentLength(file.contentLength())
                .eTag(file.etag())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .header(HttpHeaders.CACHE_CONTROL, "private, no-cache")
                .body(body);
    }
}
