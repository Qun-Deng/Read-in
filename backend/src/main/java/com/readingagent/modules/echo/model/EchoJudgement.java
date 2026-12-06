package com.readingagent.modules.echo.model;

public record EchoJudgement(
        String candidateKey,
        EchoRelationType relationType,
        String explanation) {
}
