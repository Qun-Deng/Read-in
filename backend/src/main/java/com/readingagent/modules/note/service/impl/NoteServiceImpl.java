package com.readingagent.modules.note.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.result.PageResult;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.book.mapper.BookMapper;
import com.readingagent.modules.book.model.entity.Book;
import com.readingagent.modules.note.mapper.NoteMapper;
import com.readingagent.modules.note.model.dto.CreateNoteRequest;
import com.readingagent.modules.note.model.dto.UpdateNoteRequest;
import com.readingagent.modules.note.model.entity.ReadingNote;
import com.readingagent.modules.note.model.vo.NoteVO;
import com.readingagent.modules.note.model.vo.NoteWithBookVO;
import com.readingagent.modules.note.service.NoteService;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class NoteServiceImpl implements NoteService {
    private static final int MAX_PAGE_SIZE = 100;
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

    @Override
    public PageResult<NoteVO> listNotes(Long bookId, int page, int size) {
        Long userId = currentUserId();
        requireOwnedBook(userId, bookId);
        if (page < 1) {
            throw new BusinessException("page must be at least 1");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new BusinessException("size must be between 1 and 100");
        }

        Page<ReadingNote> result = noteMapper.selectPage(Page.of(page, size),
                Wrappers.<ReadingNote>lambdaQuery()
                        .eq(ReadingNote::getUserId, userId)
                        .eq(ReadingNote::getBookId, bookId)
                        .orderByDesc(ReadingNote::getCreatedAt)
                        .orderByDesc(ReadingNote::getId));
        List<NoteVO> records = result.getRecords().stream().map(NoteVO::from).toList();
        return new PageResult<>(records, page, size, result.getTotal(), result.getPages());
    }

    @Override
    public PageResult<NoteWithBookVO> listAllNotes(int page, int size, String keywordValue, Long bookId) {
        Long userId = currentUserId();
        validatePagination(page, size);
        if (bookId != null && bookId <= 0) {
            throw new BusinessException("bookId must be positive");
        }
        String keyword = normalizeKeyword(keywordValue);
        Page<NoteWithBookVO> result = noteMapper.selectGlobalPage(
                Page.of(page, size), userId, bookId, keyword);
        return new PageResult<>(result.getRecords(), page, size, result.getTotal(), result.getPages());
    }

    @Override
    public NoteVO updateNote(Long noteId, UpdateNoteRequest request) {
        Long userId = currentUserId();
        if (noteId == null || noteId <= 0) {
            throw noteNotFound();
        }
        if (request.cfi() == null && request.quote() == null && request.content() == null) {
            throw new BusinessException("At least one note field must be provided");
        }

        var update = Wrappers.<ReadingNote>lambdaUpdate()
                .eq(ReadingNote::getId, noteId)
                .eq(ReadingNote::getUserId, userId)
                .set(ReadingNote::getUpdatedAt, OffsetDateTime.now(ZoneOffset.UTC));
        if (request.cfi() != null) {
            update.set(ReadingNote::getCfi, normalizeOptional(request.cfi()));
        }
        if (request.quote() != null) {
            update.set(ReadingNote::getQuote, normalizeOptional(request.quote()));
        }
        if (request.content() != null) {
            String content = request.content().trim();
            if (content.isEmpty()) {
                throw new BusinessException("content must not be blank");
            }
            update.set(ReadingNote::getContent, content);
        }
        int updated = noteMapper.update(null, update);
        if (updated == 0) {
            throw noteNotFound();
        }
        ReadingNote note = noteMapper.selectOne(Wrappers.<ReadingNote>lambdaQuery()
                .eq(ReadingNote::getId, noteId)
                .eq(ReadingNote::getUserId, userId));
        if (note == null) {
            throw noteNotFound();
        }
        return NoteVO.from(note);
    }

    @Override
    public void deleteNote(Long noteId) {
        Long userId = currentUserId();
        if (noteId == null || noteId <= 0) {
            throw noteNotFound();
        }
        int deleted = noteMapper.delete(Wrappers.<ReadingNote>lambdaQuery()
                .eq(ReadingNote::getId, noteId)
                .eq(ReadingNote::getUserId, userId));
        if (deleted == 0) {
            throw noteNotFound();
        }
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

    private void validatePagination(int page, int size) {
        if (page < 1) {
            throw new BusinessException("page must be at least 1");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new BusinessException("size must be between 1 and 100");
        }
    }

    private String normalizeKeyword(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim();
        if (normalized.length() > 100) {
            throw new BusinessException("keyword must not exceed 100 characters");
        }
        return normalized;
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

    private BusinessException noteNotFound() {
        return new BusinessException(404, "Note not found");
    }
}
