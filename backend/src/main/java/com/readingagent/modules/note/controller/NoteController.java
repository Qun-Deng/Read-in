package com.readingagent.modules.note.controller;

import com.readingagent.common.result.Result;
import com.readingagent.common.security.AiRateLimiter;
import com.readingagent.common.result.PageResult;
import com.readingagent.modules.note.model.dto.CreateNoteRequest;
import com.readingagent.modules.note.model.vo.NoteVO;
import com.readingagent.modules.note.model.vo.NoteExport;
import com.readingagent.modules.note.service.NoteService;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/books/{bookId}/notes")
public class NoteController {
    private final NoteService noteService;
    private final AiRateLimiter rateLimiter;

    public NoteController(NoteService noteService, AiRateLimiter rateLimiter) {
        this.noteService = noteService;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping
    public Result<NoteVO> create(
            @PathVariable Long bookId,
            @Valid @RequestBody CreateNoteRequest request) {
        rateLimiter.checkCurrentUserRequest();
        return Result.success(noteService.createNote(bookId, request));
    }

    @GetMapping
    public Result<PageResult<NoteVO>> list(
            @PathVariable Long bookId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return Result.success(noteService.listNotes(bookId, page, size));
    }

    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@PathVariable Long bookId) {
        NoteExport noteExport = noteService.exportBookNotes(bookId);
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "markdown", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(noteExport.filename(), StandardCharsets.UTF_8)
                        .build()
                        .toString())
                .body(noteExport.content().getBytes(StandardCharsets.UTF_8));
    }
}
