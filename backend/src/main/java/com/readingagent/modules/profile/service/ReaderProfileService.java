package com.readingagent.modules.profile.service;

import com.readingagent.modules.profile.model.dto.CreatePreferenceRequest;
import com.readingagent.modules.profile.model.dto.UpdatePreferenceRequest;
import com.readingagent.modules.profile.model.vo.ProfileFacetVO;
import com.readingagent.modules.profile.model.vo.ReaderProfileVO;

public interface ReaderProfileService {

    ReaderProfileVO getProfile();

    ProfileFacetVO createPreference(CreatePreferenceRequest request);

    ProfileFacetVO updatePreference(Long facetId, UpdatePreferenceRequest request);

    ReaderProfileVO deletePreference(Long facetId);
}
