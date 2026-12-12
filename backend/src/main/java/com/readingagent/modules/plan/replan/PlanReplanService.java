package com.readingagent.modules.plan.replan;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.plan.model.PlanProposal;
import com.readingagent.modules.plan.model.ReplanTrigger;
import com.readingagent.modules.plan.model.dto.CreateReplanProposalRequest;
import com.readingagent.modules.plan.model.vo.PlanProposalVO;
import com.readingagent.modules.plan.persistence.ReadingPlanStore;
import com.readingagent.modules.plan.service.PlanProposalService;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class PlanReplanService {
    private final ReadingPlanStore store;
    private final PlanReplanGenerator generator;
    private final PlanProposalService proposals;
    private final ObjectMapper objectMapper;
    private final long proposalTtlMinutes;

    public PlanReplanService(
            ReadingPlanStore store,
            PlanReplanGenerator generator,
            PlanProposalService proposals,
            ObjectMapper objectMapper,
            @Value("${plan.proposal.ttl-minutes:30}") long proposalTtlMinutes) {
        if (proposalTtlMinutes < 1) {
            throw new IllegalArgumentException("proposalTtlMinutes must be positive");
        }
        this.store = store;
        this.generator = generator;
        this.proposals = proposals;
        this.objectMapper = objectMapper;
        this.proposalTtlMinutes = proposalTtlMinutes;
    }

    public PlanProposalVO createManual(CreateReplanProposalRequest request) {
        return proposeAdjusted(request.requestId(), null);
    }

    /**
     * Generates a reading plan adjustment proposal, optionally overriding the future daily reading minutes
     * when explicitly requested by the reader through the Reading Agent.
     */
    public PlanProposalVO proposeAdjusted(UUID requestId, Integer targetDailyMinutes) {
        PlanProposal existing = store.findProposalByRequest(requestId);
        if (existing != null) {
            if (existing.kind() != PlanProposal.Kind.REPLAN) {
                throw new BusinessException(
                        409, "requestId was already used for another plan request");
            }
            return proposals.getProposal(existing.id());
        }
        return evaluate(ReplanTrigger.MANUAL, requestId, targetDailyMinutes);
    }

    public PlanProposalVO evaluateScheduled() {
        return evaluate(ReplanTrigger.SCHEDULED, UUID.randomUUID(), null);
    }

    private PlanProposalVO evaluate(ReplanTrigger trigger, UUID requestId, Integer targetDailyMinutes) {
        PlanReplanGenerator.Preparation preparation = targetDailyMinutes != null
                ? generator.prepareAdjusted(trigger, targetDailyMinutes)
                : generator.prepare(trigger);
        PlanProposal existing = store.findPendingProposalByDedupKey(
                preparation.input().dedupKey());
        if (existing != null) {
            return proposals.getProposal(existing.id());
        }
        String explanation = generator.explain(preparation);
        PlanProposal stored = store.savePending(new PlanProposal.Pending(
                requestId,
                preparation.input().dedupKey(),
                PlanProposal.Kind.REPLAN,
                preparation.basePlan().id(),
                preparation.basePlan().version(),
                write(preparation.input()),
                write(preparation.draft()),
                explanation,
                OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(proposalTtlMinutes)));
        return proposals.getProposal(stored.id());
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize replan proposal", exception);
        }
    }
}
