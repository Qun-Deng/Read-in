package com.readingagent.modules.profile.evidence.model;

public record ProfileEvidenceQuery(
        int sessionLimit,
        int bookLimit,
        int noteLimit,
        int echoLimit) {

    public ProfileEvidenceQuery {
        validate(sessionLimit, "sessionLimit");
        validate(bookLimit, "bookLimit");
        validate(noteLimit, "noteLimit");
        validate(echoLimit, "echoLimit");
    }

    private static void validate(int value, String name) {
        if (value < 1 || value > 20) {
            throw new IllegalArgumentException(name + " must be between 1 and 20");
        }
    }
}
