package com.readingagent.modules.plan.model;

import java.time.OffsetDateTime;
import java.util.UUID;

public record PlanProposal(
        Long id, UUID requestId, String dedupKey, Kind kind, Status status,
        Long basePlanId, Long basePlanVersion, String inputJson, String draftJson,
        String explanation, OffsetDateTime expiresAt, OffsetDateTime confirmedAt, OffsetDateTime createdAt) {

    public enum Kind { INITIAL, REPLAN }

    public enum Status { PENDING, CONFIRMED, REJECTED, EXPIRED }

    public record Pending(
            UUID requestId, String dedupKey, Kind kind, Long basePlanId, Long basePlanVersion,
            String inputJson, String draftJson, String explanation, OffsetDateTime expiresAt) {}
}
