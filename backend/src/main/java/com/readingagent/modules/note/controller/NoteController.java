package com.readingagent.modules.note.controller;

import com.readingagent.common.result.Result;
import com.readingagent.common.result.PageResult;
import com.readingagent.modules.note.model.dto.CreateNoteRequest;
import com.readingagent.modules.note.model.vo.NoteVO;
import com.readingagent.modules.note.service.NoteService;
import jakarta.validation.Valid;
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

    public NoteController(NoteService noteService) {
        this.noteService = noteService;
    }

    @PostMapping
    public Result<NoteVO> create(
            @PathVariable Long bookId,
            @Valid @RequestBody CreateNoteRequest request) {
        return Result.success(noteService.createNote(bookId, request));
    }

    @GetMapping
    public Result<PageResult<NoteVO>> list(
            @PathVariable Long bookId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return Result.success(noteService.listNotes(bookId, page, size));
    }
}
