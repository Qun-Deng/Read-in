package com.readingagent.modules.note.controller;

import com.readingagent.common.result.Result;
import com.readingagent.modules.note.model.dto.UpdateNoteRequest;
import com.readingagent.modules.note.model.vo.NoteVO;
import com.readingagent.modules.note.service.NoteService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/notes")
public class NoteManagementController {
    private final NoteService noteService;

    public NoteManagementController(NoteService noteService) {
        this.noteService = noteService;
    }

    @PatchMapping("/{noteId}")
    public Result<NoteVO> update(
            @PathVariable Long noteId,
            @Valid @RequestBody UpdateNoteRequest request) {
        return Result.success(noteService.updateNote(noteId, request));
    }

    @DeleteMapping("/{noteId}")
    public Result<Void> delete(@PathVariable Long noteId) {
        noteService.deleteNote(noteId);
        return Result.success();
    }
}
