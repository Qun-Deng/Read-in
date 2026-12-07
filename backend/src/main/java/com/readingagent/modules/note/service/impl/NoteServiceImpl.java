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
import com.readingagent.modules.note.model.NoteColor;
import com.readingagent.modules.note.model.entity.ReadingNote;
import com.readingagent.modules.note.model.vo.NoteExport;
import com.readingagent.modules.note.model.vo.NoteVO;
import com.readingagent.modules.note.model.vo.NoteWithBookVO;
import com.readingagent.modules.graph.index.KnowledgeSourceRegistry;
import com.readingagent.modules.note.event.NoteEventOutbox;
import com.readingagent.modules.note.service.NoteService;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NoteServiceImpl implements NoteService {
    private static final int MAX_PAGE_SIZE = 100;
    private static final String BOOK_NOT_FOUND_MESSAGE = "\u4e66\u7c4d\u4e0d\u5b58\u5728";

    private final NoteMapper noteMapper;
    private final BookMapper bookMapper;
    private final NoteEventOutbox noteEventOutbox;
    private final KnowledgeSourceRegistry knowledgeSources;

    public NoteServiceImpl(
            NoteMapper noteMapper,
            BookMapper bookMapper,
            NoteEventOutbox noteEventOutbox,
            KnowledgeSourceRegistry knowledgeSources) {
        this.noteMapper = noteMapper;
        this.bookMapper = bookMapper;
        this.noteEventOutbox = noteEventOutbox;
        this.knowledgeSources = knowledgeSources;
    }

    @Override
    @Transactional
    public NoteVO createNote(Long bookId, CreateNoteRequest request) {
        Long userId = currentUserId();
        requireOwnedBook(userId, bookId);

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        ReadingNote note = new ReadingNote();
        note.setUserId(userId);
        note.setBookId(bookId);
        note.setCfi(request.cfiRange().trim());
        note.setQuote(request.quoteText().trim());
        note.setChapterTitle(normalizeOptional(request.chapterTitle()));
        note.setContent(normalizeOptional(request.noteContent()));
        note.setColor(request.color().name());
        note.setCreatedAt(now);
        note.setUpdatedAt(now);
        noteMapper.insert(note);
        if (note.getId() == null) {
            throw new IllegalStateException("Note insert did not return an ID");
        }
        noteEventOutbox.noteCreated(note.getId(), userId);
        knowledgeSources.noteSaved(userId, bookId, note.getId());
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
    public PageResult<NoteWithBookVO> searchNotes(
            int page, int size, String keywordValue, NoteColor color, Long bookId) {
        Long userId = currentUserId();
        validatePaging(page, size);
        if (bookId != null) requireOwnedBook(userId, bookId);
        String keyword = normalizeKeyword(keywordValue);
        String colorValue = color == null ? null : color.name();
        long offset = (long) (page - 1) * size;
        var records = noteMapper.searchNotes(
                userId, bookId, colorValue, keyword, size, offset);
        long total = noteMapper.countNotes(userId, bookId, colorValue, keyword);
        long pages = total == 0 ? 0 : (total + size - 1) / size;
        return new PageResult<>(records, page, size, total, pages);
    }

    @Override
    @Transactional
    public NoteVO updateNote(Long noteId, UpdateNoteRequest request) {
        Long userId = currentUserId();
        if (noteId == null || noteId <= 0) {
            throw noteNotFound();
        }
        if (request.noteContent() == null && request.color() == null) {
            throw new BusinessException("At least one note field must be provided");
        }

        var update = Wrappers.<ReadingNote>lambdaUpdate()
                .eq(ReadingNote::getId, noteId)
                .eq(ReadingNote::getUserId, userId)
                .set(ReadingNote::getUpdatedAt, OffsetDateTime.now(ZoneOffset.UTC));
        if (request.noteContent() != null) {
            update.set(ReadingNote::getContent, normalizeOptional(request.noteContent()));
        }
        if (request.color() != null) {
            update.set(ReadingNote::getColor, request.color().name());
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
        if (request.noteContent() != null) {
            knowledgeSources.noteSaved(userId, note.getBookId(), noteId);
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

    @Override
    public NoteExport exportBookNotes(Long bookId) {
        Long userId = currentUserId();
        Book book = requireOwnedBook(userId, bookId);
        List<ReadingNote> notes = noteMapper.selectList(Wrappers.<ReadingNote>lambdaQuery()
                .eq(ReadingNote::getUserId, userId)
                .eq(ReadingNote::getBookId, bookId)
                .orderByAsc(ReadingNote::getCreatedAt)
                .orderByAsc(ReadingNote::getId));

        StringBuilder markdown = new StringBuilder("# ").append(book.getTitle()).append("\n\n");
        if (notes.isEmpty()) {
            markdown.append("_No notes yet._\n");
        }
        for (ReadingNote note : notes) {
            String chapterTitle = note.getChapterTitle() == null
                    ? "Unknown chapter" : note.getChapterTitle();
            markdown.append("## ").append(chapterTitle).append("\n\n");
            if (note.getQuote() != null) {
                markdown.append("> ")
                        .append(note.getQuote().replace("\n", "\n> "))
                        .append("\n\n");
            }
            if (note.getContent() != null) {
                markdown.append(note.getContent()).append("\n\n");
            }
            markdown.append("---\n\n");
        }
        return new NoteExport(exportFilename(book), markdown.toString());
    }

    private Book requireOwnedBook(Long userId, Long bookId) {
        if (bookId == null || bookId <= 0) {
            throw bookNotFound();
        }
        Book book = bookMapper.selectOne(Wrappers.<Book>lambdaQuery()
                .eq(Book::getId, bookId)
                .eq(Book::getUserId, userId));
        if (book == null) {
            throw bookNotFound();
        }
        return book;
    }

    private String normalizeOptional(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private void validatePaging(int page, int size) {
        if (page < 1) {
            throw new BusinessException("page must be at least 1");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new BusinessException("size must be between 1 and 100");
        }
    }

    private String normalizeKeyword(String value) {
        if (value == null || value.isBlank()) return null;
        String keyword = value.trim();
        if (keyword.length() > 100) {
            throw new BusinessException("keyword must not exceed 100 characters");
        }
        return keyword;
    }

    private String exportFilename(Book book) {
        String safeTitle = book.getTitle()
                .replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_")
                .trim();
        if (safeTitle.isBlank()) safeTitle = "book-" + book.getId();
        return safeTitle + "-notes.md";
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
