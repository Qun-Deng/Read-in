package com.readingagent.modules.reading.service;

import com.readingagent.modules.reading.model.dto.UpdateProgressRequest;
import com.readingagent.modules.reading.model.vo.ReadingProgressVO;

public interface ReadingService {

    ReadingProgressVO updateProgress(Long bookId, UpdateProgressRequest request);

    ReadingProgressVO getProgress(Long bookId);
}
