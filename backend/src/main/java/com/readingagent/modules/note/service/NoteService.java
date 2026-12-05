package com.readingagent.modules.note.service;

import com.readingagent.common.result.PageResult;
import com.readingagent.modules.note.model.dto.CreateNoteRequest;
import com.readingagent.modules.note.model.dto.UpdateNoteRequest;
import com.readingagent.modules.note.model.vo.NoteVO;
import com.readingagent.modules.note.model.vo.NoteWithBookVO;

public interface NoteService {

    NoteVO createNote(Long bookId, CreateNoteRequest request);

    PageResult<NoteVO> listNotes(Long bookId, int page, int size);

    PageResult<NoteWithBookVO> listAllNotes(int page, int size, String keyword, Long bookId);

    NoteVO updateNote(Long noteId, UpdateNoteRequest request);

    void deleteNote(Long noteId);
}
