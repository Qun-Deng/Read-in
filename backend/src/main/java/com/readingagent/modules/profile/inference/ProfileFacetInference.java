package com.readingagent.modules.profile.inference;

import com.readingagent.modules.profile.evidence.model.ProfileEvidenceBundle;
import com.readingagent.modules.profile.model.entity.ProfileFacet;
import java.util.List;

public interface ProfileFacetInference {

    List<InferredFacetDraft> infer(
            List<ProfileFacet> explicitPreferences,
            ProfileEvidenceBundle evidence);
}
