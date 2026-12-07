package com.readingagent.modules.assistant.model.vo;

/** Something the reader can act on under an answer. PLAN_PROPOSAL: a plan change awaiting confirmation. */
public record AssistantActionVO(String type, Long proposalId, String summary) {
    public static final String PLAN_PROPOSAL = "PLAN_PROPOSAL";
}
