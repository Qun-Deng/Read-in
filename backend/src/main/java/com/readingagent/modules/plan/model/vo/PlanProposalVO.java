package com.readingagent.modules.plan.model.vo;

import com.readingagent.modules.plan.model.PlanDraft;
import com.readingagent.modules.plan.model.PlanProposal;
import com.readingagent.modules.plan.model.PlanProposalInput;
import java.time.OffsetDateTime;
import java.util.UUID;

public record PlanProposalVO(
        Long id,
        UUID requestId,
        PlanProposal.Kind kind,
        PlanProposal.Status status,
        Long basePlanId,
        Long basePlanVersion,
        PlanProposalInput input,
        PlanDraft draft,
        String explanation,
        OffsetDateTime expiresAt,
        OffsetDateTime confirmedAt,
        OffsetDateTime createdAt) {
}
