package com.readingagent.modules.note.service;

import com.readingagent.common.result.PageResult;
import com.readingagent.modules.note.model.dto.CreateNoteRequest;
import com.readingagent.modules.note.model.dto.UpdateNoteRequest;
import com.readingagent.modules.note.model.vo.NoteVO;

public interface NoteService {

    NoteVO createNote(Long bookId, CreateNoteRequest request);

    PageResult<NoteVO> listNotes(Long bookId, int page, int size);

    NoteVO updateNote(Long noteId, UpdateNoteRequest request);

    void deleteNote(Long noteId);
}
