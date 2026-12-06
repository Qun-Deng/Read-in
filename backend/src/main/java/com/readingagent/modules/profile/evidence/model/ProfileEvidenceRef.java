package com.readingagent.modules.profile.evidence.model;

public record ProfileEvidenceRef(
        String key,
        ProfileEvidenceType type,
        Long sourceId,
        Long bookId,
        String label) {
}
