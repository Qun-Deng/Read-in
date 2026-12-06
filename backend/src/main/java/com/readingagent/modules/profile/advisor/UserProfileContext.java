package com.readingagent.modules.profile.advisor;

import com.readingagent.modules.profile.model.vo.ProfileFacetVO;
import java.util.List;

public record UserProfileContext(
        long profileVersion,
        String systemGuidance,
        String referenceData,
        List<ProfileFacetVO> includedFacets,
        List<Long> omittedFacetIds,
        int totalTokens,
        String omissionReason) {

    public UserProfileContext {
        includedFacets = List.copyOf(includedFacets);
        omittedFacetIds = List.copyOf(omittedFacetIds);
    }

    public boolean truncated() {
        return !omittedFacetIds.isEmpty();
    }
}
