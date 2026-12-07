package com.readingagent.modules.plan.persistence;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.plan.model.PlanProposal;
import com.readingagent.modules.plan.model.ReadingPlan;
import com.readingagent.modules.plan.model.ReadingPlanItem;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ReadingPlanStore {
    private final PlanProposalMapper proposals;
    private final ReadingPlanMapper plans;

    ReadingPlanStore(PlanProposalMapper proposals, ReadingPlanMapper plans) {
        this.proposals = proposals;
        this.plans = plans;
    }

    @Transactional
    public PlanProposal savePending(PlanProposal.Pending pending) {
        Long userId = currentUserId();
        proposals.expireDue(userId);
        proposals.insertPending(userId, pending);
        PlanProposal stored = proposals.findMatchingRequest(userId, pending);
        if (stored == null && pending.dedupKey() != null) {
            stored = proposals.findPendingByDedupKey(userId, pending.dedupKey());
        }
        if (stored == null) {
            throw new BusinessException(409, "Plan proposal conflicts with an existing request or plan");
        }
        return stored;
    }

    @Transactional
    public PlanProposal findProposal(long proposalId) {
        Long userId = currentUserId();
        proposals.expireDue(userId);
        return proposals.find(userId, proposalId);
    }

    @Transactional
    public PlanProposal findProposalByRequest(UUID requestId) {
        Long userId = currentUserId();
        proposals.expireDue(userId);
        return proposals.findByRequest(userId, requestId);
    }

    @Transactional
    public PlanProposal findPendingProposalByDedupKey(String dedupKey) {
        Long userId = currentUserId();
        proposals.expireDue(userId);
        return proposals.findPendingByDedupKey(userId, dedupKey);
    }

    @Transactional
    public boolean recordRejection(long proposalId) {
        Long userId = currentUserId();
        proposals.expireDue(userId);
        return proposals.recordDecision(userId, proposalId, PlanProposal.Status.REJECTED) == 1;
    }

    // The caller supplies the validated slots after explicit user confirmation, never raw draft JSON.
    @Transactional
    public ReadingPlan saveConfirmedVersion(long proposalId, LocalDate start, LocalDate end,
                                            int dailyMinutes, List<ReadingPlanItem.Slot> slots) {
        Long userId = currentUserId();
        if (proposals.recordDecision(userId, proposalId, PlanProposal.Status.CONFIRMED) == 0) {
            proposals.expireDue(userId);
            return plans.findByProposal(userId, proposalId);
        }
        PlanProposal source = proposals.find(userId, proposalId);
        if (source.kind() == PlanProposal.Kind.REPLAN
                && plans.supersede(userId, source.basePlanId(), source.basePlanVersion()) != 1) {
            throw new BusinessException(409, "Base plan is no longer active");
        }
        Long planId = plans.insertVersion(userId, proposalId, start, end, dailyMinutes);
        if (planId == null) {
            throw new BusinessException(409, "Plan version already exists");
        }
        if (slots == null || slots.isEmpty() || plans.insertItems(userId, planId, slots) != slots.size()) {
            throw new BusinessException(409, "Plan items do not match the user's books or schedule");
        }
        return plans.find(userId, planId);
    }

    public ReadingPlan active() {
        return plans.active(currentUserId());
    }

    public ReadingPlan findPlan(long planId) {
        return plans.find(currentUserId(), planId);
    }

    public ReadingPlan findPlanByProposal(long proposalId) {
        return plans.findByProposal(currentUserId(), proposalId);
    }

    public List<ReadingPlanItem> items(long planId) {
        return plans.items(currentUserId(), planId);
    }

    @Transactional
    public ReadingPlanItem updateActiveItemStatus(
            long itemId, ReadingPlanItem.Status status) {
        Long userId = currentUserId();
        Long updatedId = plans.updateActiveStatus(userId, itemId, status);
        ReadingPlanItem item = plans.findOwnedItem(userId, itemId);
        if (updatedId == null) {
            if (item == null) {
                throw new BusinessException(404, "Plan item not found");
            }
            throw new BusinessException(409, "Only active plan items can be updated");
        }
        if (item == null) {
            throw new IllegalStateException("Updated plan item disappeared");
        }
        return item;
    }

    public List<Long> activePlanUserIdsForScheduler(long afterUserId, int limit) {
        return plans.activeUserIds(afterUserId, limit);
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }
}
