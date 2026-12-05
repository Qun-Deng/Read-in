package com.readingagent.modules.note.service;

import com.readingagent.modules.note.model.dto.CreateNoteRequest;
import com.readingagent.modules.note.model.vo.NoteVO;

public interface NoteService {

    NoteVO createNote(Long bookId, CreateNoteRequest request);
}
