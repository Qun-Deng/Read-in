package com.readingagent.modules.reflection.service;

import com.readingagent.common.result.PageResult;
import com.readingagent.modules.reflection.model.dto.CreateReflectionRequest;
import com.readingagent.modules.reflection.model.dto.UpdateReflectionRequest;
import com.readingagent.modules.reflection.model.vo.ReflectionVO;

public interface ReflectionService {
    ReflectionVO create(Long bookId, CreateReflectionRequest request);

    PageResult<ReflectionVO> list(Long bookId, int page, int size);

    ReflectionVO update(Long reflectionId, UpdateReflectionRequest request);

    void delete(Long reflectionId);
}
