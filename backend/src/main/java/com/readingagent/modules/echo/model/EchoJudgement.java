package com.readingagent.modules.echo.model;

/** confidence is 0..1 as reported by the judge; null when it gave none. */
public record EchoJudgement(
        String candidateKey,
        EchoRelationType relationType,
        String explanation,
        Double confidence) {

    public EchoJudgement(String candidateKey, EchoRelationType relationType, String explanation) {
        this(candidateKey, relationType, explanation, null);
    }
}
