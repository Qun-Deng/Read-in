package com.readingagent.modules.profile.controller;

import com.readingagent.common.result.Result;
import com.readingagent.common.security.AiRateLimiter;
import com.readingagent.modules.profile.advisor.ProfileAdviceVO;
import com.readingagent.modules.profile.advisor.UserProfileAdvisor;
import com.readingagent.modules.profile.model.dto.CreatePreferenceRequest;
import com.readingagent.modules.profile.model.dto.RefreshProfileRequest;
import com.readingagent.modules.profile.model.dto.UpdatePreferenceRequest;
import com.readingagent.modules.profile.model.vo.ProfileFacetVO;
import com.readingagent.modules.profile.model.vo.ReaderProfileVO;
import com.readingagent.modules.profile.service.ReaderProfileService;
import com.readingagent.modules.profile.service.impl.ReaderProfileInferenceService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** @deprecated Frozen profile API for existing settings and demo clients. */
@Deprecated
@RestController
@RequestMapping("/api/profile")
public class ReaderProfileController {
    private final ReaderProfileService profileService;
    private final ReaderProfileInferenceService inferenceService;
    private final UserProfileAdvisor advisor;
    private final AiRateLimiter rateLimiter;

    public ReaderProfileController(
            ReaderProfileService profileService,
            ReaderProfileInferenceService inferenceService,
            UserProfileAdvisor advisor,
            AiRateLimiter rateLimiter) {
        this.profileService = profileService;
        this.inferenceService = inferenceService;
        this.advisor = advisor;
        this.rateLimiter = rateLimiter;
    }

    @GetMapping
    public Result<ReaderProfileVO> get() {
        return Result.success(profileService.getProfile());
    }

    @PostMapping("/preferences")
    public Result<ProfileFacetVO> create(@Valid @RequestBody CreatePreferenceRequest request) {
        return Result.success(profileService.createPreference(request));
    }

    @PutMapping("/preferences/{facetId}")
    public Result<ProfileFacetVO> update(
            @PathVariable Long facetId,
            @Valid @RequestBody UpdatePreferenceRequest request) {
        return Result.success(profileService.updatePreference(facetId, request));
    }

    @DeleteMapping("/preferences/{facetId}")
    public Result<ReaderProfileVO> delete(@PathVariable Long facetId) {
        return Result.success(profileService.deletePreference(facetId));
    }

    @PostMapping("/refresh")
    public Result<ReaderProfileVO> refresh(@Valid @RequestBody RefreshProfileRequest request) {
        rateLimiter.checkCurrentUserRequest();
        return Result.success(inferenceService.refresh(request.requestId()));
    }

    @GetMapping("/advice")
    public Result<ProfileAdviceVO> advice() {
        return Result.success(ProfileAdviceVO.from(advisor.advise()));
    }
}
