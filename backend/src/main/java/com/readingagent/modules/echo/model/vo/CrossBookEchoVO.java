package com.readingagent.modules.echo.model.vo;

import com.readingagent.modules.echo.model.EchoCandidateType;
import com.readingagent.modules.echo.model.EchoRelationType;
import com.readingagent.modules.echo.model.EchoStatus;
import java.time.OffsetDateTime;

public record CrossBookEchoVO(
        Long id,
        EchoStatus status,
        EchoCandidateType candidateType,
        EchoRelationType relationType,
        String explanation,
        EchoEvidenceVO source,
        EchoEvidenceVO candidate,
        OffsetDateTime createdAt,
        OffsetDateTime savedAt,
        OffsetDateTime ignoredUntil) {
}
