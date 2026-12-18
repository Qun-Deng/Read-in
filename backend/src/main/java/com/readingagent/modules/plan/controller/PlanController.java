package com.readingagent.modules.plan.controller;

import com.readingagent.common.result.Result;
import com.readingagent.common.security.AiRateLimiter;
import com.readingagent.modules.plan.model.dto.CreatePlanProposalRequest;
import com.readingagent.modules.plan.model.dto.CreateReplanProposalRequest;
import com.readingagent.modules.plan.model.vo.PlanProposalVO;
import com.readingagent.modules.plan.model.vo.ReadingPlanVO;
import com.readingagent.modules.plan.replan.PlanReplanService;
import com.readingagent.modules.plan.service.PlanProposalService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/plans")
public class PlanController {
    private final PlanProposalService plans;
    private final PlanReplanService replans;
    private final int bookLimit;
    private final AiRateLimiter rateLimiter;

    public PlanController(PlanProposalService plans, PlanReplanService replans,
                          @Value("${plan.agent.book-limit:10}") int bookLimit,
                          AiRateLimiter rateLimiter) {
        this.plans = plans;
        this.replans = replans;
        this.bookLimit = bookLimit;
        this.rateLimiter = rateLimiter;
    }

    @GetMapping("/book-limit")
    public Result<Integer> bookLimit() {
        return Result.success(bookLimit);
    }

    @PostMapping("/proposals")
    public Result<PlanProposalVO> createProposal(
            @Valid @RequestBody CreatePlanProposalRequest request) {
        rateLimiter.checkCurrentUserRequest();
        return Result.success(plans.create(request));
    }

    @GetMapping("/proposals/{proposalId}")
    public Result<PlanProposalVO> getProposal(@PathVariable Long proposalId) {
        return Result.success(plans.getProposal(proposalId));
    }

    @PostMapping("/replan-proposals")
    public Result<PlanProposalVO> createReplan(
            @Valid @RequestBody CreateReplanProposalRequest request) {
        rateLimiter.checkCurrentUserRequest();
        return Result.success(replans.createManual(request));
    }

    @PostMapping("/proposals/{proposalId}/confirm")
    public Result<ReadingPlanVO> confirm(@PathVariable Long proposalId) {
        rateLimiter.checkCurrentUserRequest();
        return Result.success(plans.confirm(proposalId));
    }

    @PostMapping("/proposals/{proposalId}/reject")
    public Result<PlanProposalVO> reject(@PathVariable Long proposalId) {
        return Result.success(plans.reject(proposalId));
    }

    @GetMapping("/active")
    public Result<ReadingPlanVO> active() {
        return Result.success(plans.active());
    }

    @GetMapping("/{planId}")
    public Result<ReadingPlanVO> getPlan(@PathVariable Long planId) {
        return Result.success(plans.getPlan(planId));
    }
}
