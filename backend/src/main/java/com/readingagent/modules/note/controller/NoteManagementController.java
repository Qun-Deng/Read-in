package com.readingagent.modules.note.controller;

import com.readingagent.common.result.Result;
import com.readingagent.common.security.AiRateLimiter;
import com.readingagent.common.result.PageResult;
import com.readingagent.modules.note.model.dto.UpdateNoteRequest;
import com.readingagent.modules.note.model.NoteColor;
import com.readingagent.modules.note.model.vo.NoteVO;
import com.readingagent.modules.note.model.vo.NoteWithBookVO;
import com.readingagent.modules.note.service.NoteService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/notes")
public class NoteManagementController {
    private final NoteService noteService;
    private final AiRateLimiter rateLimiter;

    public NoteManagementController(NoteService noteService, AiRateLimiter rateLimiter) {
        this.noteService = noteService;
        this.rateLimiter = rateLimiter;
    }

    @GetMapping
    public Result<PageResult<NoteWithBookVO>> search(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) NoteColor color,
            @RequestParam(required = false) Long bookId) {
        return Result.success(noteService.searchNotes(page, size, keyword, color, bookId));
    }

    @PatchMapping("/{noteId}")
    public Result<NoteVO> update(
            @PathVariable Long noteId,
            @Valid @RequestBody UpdateNoteRequest request) {
        rateLimiter.checkCurrentUserRequest();
        return Result.success(noteService.updateNote(noteId, request));
    }

    @DeleteMapping("/{noteId}")
    public Result<Void> delete(@PathVariable Long noteId) {
        rateLimiter.checkCurrentUserRequest();
        noteService.deleteNote(noteId);
        return Result.success();
    }
}
