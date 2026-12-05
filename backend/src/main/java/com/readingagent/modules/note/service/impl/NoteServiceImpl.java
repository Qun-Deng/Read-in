package com.readingagent.modules.note.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.book.mapper.BookMapper;
import com.readingagent.modules.book.model.entity.Book;
import com.readingagent.modules.note.mapper.NoteMapper;
import com.readingagent.modules.note.model.dto.CreateNoteRequest;
import com.readingagent.modules.note.model.entity.ReadingNote;
import com.readingagent.modules.note.model.vo.NoteVO;
import com.readingagent.modules.note.service.NoteService;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.stereotype.Service;

@Service
public class NoteServiceImpl implements NoteService {
    private static final String BOOK_NOT_FOUND_MESSAGE = "\u4e66\u7c4d\u4e0d\u5b58\u5728";

    private final NoteMapper noteMapper;
    private final BookMapper bookMapper;

    public NoteServiceImpl(NoteMapper noteMapper, BookMapper bookMapper) {
        this.noteMapper = noteMapper;
        this.bookMapper = bookMapper;
    }

    @Override
    public NoteVO createNote(Long bookId, CreateNoteRequest request) {
        Long userId = currentUserId();
        requireOwnedBook(userId, bookId);

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        ReadingNote note = new ReadingNote();
        note.setUserId(userId);
        note.setBookId(bookId);
        note.setCfi(normalizeOptional(request.cfi()));
        note.setQuote(normalizeOptional(request.quote()));
        note.setContent(request.content().trim());
        note.setCreatedAt(now);
        note.setUpdatedAt(now);
        noteMapper.insert(note);
        if (note.getId() == null) {
            throw new IllegalStateException("Note insert did not return an ID");
        }
        return NoteVO.from(note);
    }

    private void requireOwnedBook(Long userId, Long bookId) {
        if (bookId == null || bookId <= 0) {
            throw bookNotFound();
        }
        Long count = bookMapper.selectCount(Wrappers.<Book>lambdaQuery()
                .eq(Book::getId, bookId)
                .eq(Book::getUserId, userId));
        if (count == 0) {
            throw bookNotFound();
        }
    }

    private String normalizeOptional(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }

    private BusinessException bookNotFound() {
        return new BusinessException(404, BOOK_NOT_FOUND_MESSAGE);
    }
}
