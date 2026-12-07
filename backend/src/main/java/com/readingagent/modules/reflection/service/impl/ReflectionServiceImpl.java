package com.readingagent.modules.reflection.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.result.PageResult;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.book.mapper.BookMapper;
import com.readingagent.modules.book.model.entity.Book;
import com.readingagent.modules.graph.index.KnowledgeSourceRegistry;
import com.readingagent.modules.reflection.mapper.ReflectionMapper;
import com.readingagent.modules.reflection.model.dto.CreateReflectionRequest;
import com.readingagent.modules.reflection.model.dto.UpdateReflectionRequest;
import com.readingagent.modules.reflection.model.entity.ReadingReflection;
import com.readingagent.modules.reflection.model.vo.ReflectionVO;
import com.readingagent.modules.reflection.service.ReflectionService;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReflectionServiceImpl implements ReflectionService {
    static final int MAX_PAGE_SIZE = 50;

    private final ReflectionMapper reflectionMapper;
    private final BookMapper bookMapper;
    private final KnowledgeSourceRegistry knowledgeSources;

    public ReflectionServiceImpl(
            ReflectionMapper reflectionMapper, BookMapper bookMapper, KnowledgeSourceRegistry knowledgeSources) {
        this.reflectionMapper = reflectionMapper;
        this.bookMapper = bookMapper;
        this.knowledgeSources = knowledgeSources;
    }

    @Override
    @Transactional
    public ReflectionVO create(Long bookId, CreateReflectionRequest request) {
        Long userId = currentUserId();
        requireOwnedBook(userId, bookId);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        ReadingReflection reflection = new ReadingReflection();
        reflection.setUserId(userId);
        reflection.setBookId(bookId);
        reflection.setSpineIndex(request.spineIndex());
        reflection.setChapterTitle(request.spineIndex() == null ? null : blankToNull(request.chapterTitle()));
        reflection.setContent(request.content().strip());
        reflection.setCreatedAt(now);
        reflection.setUpdatedAt(now);
        reflectionMapper.insert(reflection);
        knowledgeSources.reflectionSaved(userId, bookId, reflection.getId());
        return reflectionMapper.findOwned(userId, reflection.getId());
    }

    @Override
    public PageResult<ReflectionVO> list(Long bookId, int page, int size) {
        Long userId = currentUserId();
        if (page < 1) {
            throw new BusinessException("page must be at least 1");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new BusinessException("size must be between 1 and " + MAX_PAGE_SIZE);
        }
        if (bookId != null) {
            requireOwnedBook(userId, bookId);
        }
        long total = reflectionMapper.countOwned(userId, bookId);
        var records = reflectionMapper.listOwned(userId, bookId, size, (long) (page - 1) * size);
        long pages = total == 0 ? 0 : (total + size - 1) / size;
        return new PageResult<>(records, page, size, total, pages);
    }

    @Override
    @Transactional
    public ReflectionVO update(Long reflectionId, UpdateReflectionRequest request) {
        Long userId = currentUserId();
        int updated = reflectionMapper.update(null, Wrappers.<ReadingReflection>lambdaUpdate()
                .eq(ReadingReflection::getId, reflectionId)
                .eq(ReadingReflection::getUserId, userId)
                .set(ReadingReflection::getContent, request.content().strip())
                .set(ReadingReflection::getUpdatedAt, OffsetDateTime.now(ZoneOffset.UTC)));
        if (updated == 0) {
            throw notFound();
        }
        ReflectionVO saved = reflectionMapper.findOwned(userId, reflectionId);
        knowledgeSources.reflectionSaved(userId, saved.bookId(), reflectionId);
        return saved;
    }

    @Override
    public void delete(Long reflectionId) {
        Long userId = currentUserId();
        int deleted = reflectionMapper.delete(Wrappers.<ReadingReflection>lambdaQuery()
                .eq(ReadingReflection::getId, reflectionId)
                .eq(ReadingReflection::getUserId, userId));
        if (deleted == 0) {
            throw notFound();
        }
    }

    private void requireOwnedBook(Long userId, Long bookId) {
        if (bookId == null || bookId <= 0 || bookMapper.selectCount(Wrappers.<Book>lambdaQuery()
                .eq(Book::getId, bookId)
                .eq(Book::getUserId, userId)) == 0) {
            throw new BusinessException(404, "书籍不存在");
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }

    private static BusinessException notFound() {
        return new BusinessException(404, "Reflection not found");
    }
}
