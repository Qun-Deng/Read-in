package com.readingagent.modules.profile.advisor;

import com.readingagent.modules.profile.model.vo.ProfileFacetVO;
import java.util.List;

public record ProfileAdviceVO(
        long profileVersion,
        List<ProfileFacetVO> includedFacets,
        List<Long> omittedFacetIds,
        int totalTokens,
        boolean truncated) {

    public static ProfileAdviceVO from(UserProfileContext context) {
        return new ProfileAdviceVO(
                context.profileVersion(),
                context.includedFacets(),
                context.omittedFacetIds(),
                context.totalTokens(),
                context.truncated());
    }
}
