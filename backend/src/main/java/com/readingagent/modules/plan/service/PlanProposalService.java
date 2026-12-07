package com.readingagent.modules.plan.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.plan.model.InitialPlanInput;
import com.readingagent.modules.plan.model.PlanDraft;
import com.readingagent.modules.plan.model.PlanProposal;
import com.readingagent.modules.plan.model.PlanProposalInput;
import com.readingagent.modules.plan.model.ReadingPlan;
import com.readingagent.modules.plan.model.ReadingPlanItem;
import com.readingagent.modules.plan.model.ReplanInput;
import com.readingagent.modules.plan.model.dto.CreatePlanProposalRequest;
import com.readingagent.modules.plan.model.vo.PlanProposalVO;
import com.readingagent.modules.plan.model.vo.ReadingPlanVO;
import com.readingagent.modules.plan.persistence.ReadingPlanStore;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PlanProposalService {
    private final ReadingPlanStore store;
    private final PlanProposalGenerator generator;
    private final PlanDraftValidator validator;
    private final ObjectMapper objectMapper;
    private final long proposalTtlMinutes;

    public PlanProposalService(
            ReadingPlanStore store,
            PlanProposalGenerator generator,
            PlanDraftValidator validator,
            ObjectMapper objectMapper,
            @Value("${plan.proposal.ttl-minutes:30}") long proposalTtlMinutes) {
        if (proposalTtlMinutes < 1) {
            throw new IllegalArgumentException("proposalTtlMinutes must be positive");
        }
        this.store = store;
        this.generator = generator;
        this.validator = validator;
        this.objectMapper = objectMapper;
        this.proposalTtlMinutes = proposalTtlMinutes;
    }

    public PlanProposalVO create(CreatePlanProposalRequest request) {
        InitialPlanInput input = request.toInput();
        String inputJson = write(input);
        PlanProposal existing = store.findProposalByRequest(request.requestId());
        if (existing != null) {
            return repeated(existing, inputJson);
        }
        if (store.active() != null) {
            throw new BusinessException(409, "An active plan already exists");
        }

        PlanDraft draft = generator.generate(input);
        String draftJson = write(draft);
        PlanProposal stored = store.savePending(new PlanProposal.Pending(
                request.requestId(),
                null,
                PlanProposal.Kind.INITIAL,
                null,
                null,
                inputJson,
                draftJson,
                explanation(draft),
                OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(proposalTtlMinutes)));
        return proposalVO(stored);
    }

    public PlanProposalVO getProposal(long proposalId) {
        return proposalVO(requireProposal(proposalId));
    }

    @Transactional
    public ReadingPlanVO confirm(long proposalId) {
        PlanProposal proposal = requireProposal(proposalId);
        if (proposal.status() == PlanProposal.Status.CONFIRMED) {
            ReadingPlan existing = store.findPlanByProposal(proposalId);
            if (existing == null) {
                throw new BusinessException(409, "Confirmed plan is unavailable");
            }
            return planVO(existing);
        }
        if (proposal.status() != PlanProposal.Status.PENDING) {
            throw new BusinessException(409, "Plan proposal is no longer pending");
        }
        ReadingPlan active = store.active();
        if (proposal.kind() == PlanProposal.Kind.INITIAL && active != null) {
            throw new BusinessException(409, "An active plan already exists");
        }
        if (proposal.kind() == PlanProposal.Kind.REPLAN
                && (active == null
                        || !active.id().equals(proposal.basePlanId())
                        || !active.version().equals(proposal.basePlanVersion()))) {
            throw new BusinessException(409, "Base plan version is no longer active");
        }

        PlanDraft draft = read(proposal.draftJson(), PlanDraft.class);
        InitialPlanInput constraints = proposal.kind() == PlanProposal.Kind.INITIAL
                ? read(proposal.inputJson(), InitialPlanInput.class)
                : draftConstraints(draft);
        if (proposal.kind() == PlanProposal.Kind.REPLAN) {
            ReplanInput replan = read(proposal.inputJson(), ReplanInput.class);
            if (replan.basePlanId() != proposal.basePlanId()
                    || replan.basePlanVersion() != proposal.basePlanVersion()
                    || draft.diff() == null
                    || draft.diff().basePlanId() != proposal.basePlanId()
                    || draft.diff().basePlanVersion() != proposal.basePlanVersion()) {
                throw new BusinessException(409, "Replan proposal base version is inconsistent");
            }
        }
        validator.validate(constraints, draft);
        List<ReadingPlanItem.Slot> slots = draft.items().stream()
                .map(item -> new ReadingPlanItem.Slot(
                        item.bookId(),
                        item.scheduledDate(),
                        item.startSpineIndex(),
                        item.startChunkIndex(),
                        item.endSpineIndex(),
                        item.endChunkIndex(),
                        item.plannedMinutes(),
                        item.position()))
                .toList();
        ReadingPlan plan = store.saveConfirmedVersion(
                proposalId, draft.startDate(), draft.endDate(), draft.dailyMinutes(), slots);
        if (plan == null) {
            throw new BusinessException(409, "Plan proposal could not be confirmed");
        }
        return planVO(plan);
    }

    @Transactional
    public PlanProposalVO reject(long proposalId) {
        PlanProposal proposal = requireProposal(proposalId);
        if (proposal.status() == PlanProposal.Status.REJECTED) {
            return proposalVO(proposal);
        }
        if (proposal.status() != PlanProposal.Status.PENDING) {
            throw new BusinessException(409, "Plan proposal is no longer pending");
        }
        if (!store.recordRejection(proposalId)) {
            throw new BusinessException(409, "Plan proposal is no longer pending");
        }
        return proposalVO(requireProposal(proposalId));
    }

    public ReadingPlanVO active() {
        ReadingPlan plan = store.active();
        return plan == null ? null : planVO(plan);
    }

    public ReadingPlanVO getPlan(long planId) {
        ReadingPlan plan = store.findPlan(planId);
        if (plan == null) {
            throw new BusinessException(404, "Reading plan not found");
        }
        return planVO(plan);
    }

    private PlanProposal requireProposal(long proposalId) {
        PlanProposal proposal = store.findProposal(proposalId);
        if (proposal == null) {
            throw new BusinessException(404, "Plan proposal not found");
        }
        return proposal;
    }

    private PlanProposalVO repeated(PlanProposal existing, String inputJson) {
        if (existing.kind() != PlanProposal.Kind.INITIAL
                || !jsonEquals(existing.inputJson(), inputJson)) {
            throw new BusinessException(409, "requestId was already used for another plan request");
        }
        return proposalVO(existing);
    }

    private PlanProposalVO proposalVO(PlanProposal proposal) {
        return new PlanProposalVO(
                proposal.id(),
                proposal.requestId(),
                proposal.kind(),
                proposal.status(),
                proposal.basePlanId(),
                proposal.basePlanVersion(),
                input(proposal),
                read(proposal.draftJson(), PlanDraft.class),
                proposal.explanation(),
                proposal.expiresAt(),
                proposal.confirmedAt(),
                proposal.createdAt());
    }

    private ReadingPlanVO planVO(ReadingPlan plan) {
        return ReadingPlanVO.from(plan, store.items(plan.id()));
    }

    private PlanProposalInput input(PlanProposal proposal) {
        return proposal.kind() == PlanProposal.Kind.REPLAN
                ? read(proposal.inputJson(), ReplanInput.class)
                : read(proposal.inputJson(), InitialPlanInput.class);
    }

    private InitialPlanInput draftConstraints(PlanDraft draft) {
        int days = Math.toIntExact(
                ChronoUnit.DAYS.between(draft.startDate(), draft.endDate()) + 1);
        return new InitialPlanInput(
                draft.startDate(),
                days,
                draft.dailyMinutes(),
                draft.items().stream().map(PlanDraft.Item::bookId).distinct().toList());
    }

    private String explanation(PlanDraft draft) {
        String capacity = draft.overCapacity()
                ? " The remaining content exceeds the selected window."
                : "";
        return "Generated " + draft.items().size()
                + " reading intervals using an estimated "
                + draft.estimatedCharsPerMinute() + " characters per minute."
                + capacity;
    }

    private boolean jsonEquals(String left, String right) {
        try {
            JsonNode first = objectMapper.readTree(left);
            JsonNode second = objectMapper.readTree(right);
            return first.equals(second);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to compare plan proposals", exception);
        }
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize plan proposal", exception);
        }
    }

    private <T> T read(String value, Class<T> type) {
        try {
            return objectMapper.readValue(value, type);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to read plan proposal", exception);
        }
    }
}
