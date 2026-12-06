package com.readingagent.modules.profile.model.vo;

import com.readingagent.modules.profile.evidence.model.ProfileEvidenceRef;
import com.readingagent.modules.profile.evidence.model.ProfileEvidenceType;

public record ProfileEvidenceVO(
        ProfileEvidenceType type,
        Long sourceId,
        Long bookId,
        String label) {

    public static ProfileEvidenceVO from(ProfileEvidenceRef evidence) {
        return new ProfileEvidenceVO(
                evidence.type(),
                evidence.sourceId(),
                evidence.bookId(),
                evidence.label());
    }
}
