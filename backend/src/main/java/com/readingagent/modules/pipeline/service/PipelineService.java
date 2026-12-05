package com.readingagent.modules.pipeline.service;

import com.readingagent.modules.pipeline.job.model.ParseJobVO;

public interface PipelineService {

    ParseJobVO enqueueBook(Long userId, Long bookId);

    ParseJobVO getStatus(Long bookId);

    ParseJobVO retry(Long bookId);
}
