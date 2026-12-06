package com.readingagent.modules.profile.evidence.model;

public record ProfileEchoEvidence(
        Long echoId,
        String relationType,
        String explanation,
        String sourceBookTitle,
        String candidateBookTitle) {

    public ProfileEvidenceRef evidence() {
        return new ProfileEvidenceRef(
                "E:" + echoId,
                ProfileEvidenceType.SAVED_ECHO,
                echoId,
                null,
                sourceBookTitle + " / " + candidateBookTitle);
    }
}
