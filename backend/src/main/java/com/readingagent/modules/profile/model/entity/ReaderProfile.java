package com.readingagent.modules.profile.model.entity;

import java.time.OffsetDateTime;
import java.util.UUID;

public record ReaderProfile(
        Long userId,
        Long version,
        UUID lastRefreshRequestId,
        OffsetDateTime refreshingSince,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
