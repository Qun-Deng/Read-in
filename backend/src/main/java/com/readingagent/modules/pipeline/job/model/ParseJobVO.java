package com.readingagent.modules.pipeline.job.model;

import com.readingagent.modules.pipeline.job.entity.ParseJob;
import java.time.OffsetDateTime;

public record ParseJobVO(
        Long id,
        Long bookId,
        String status,
        Integer totalChunks,
        String errorMessage,
        Integer attemptCount,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    public static ParseJobVO from(ParseJob job) {
        return new ParseJobVO(job.getId(), job.getBookId(), job.getStatus(),
                job.getTotalChunks(), job.getErrorMessage(), job.getAttemptCount(),
                job.getCreatedAt(), job.getUpdatedAt());
    }
}
