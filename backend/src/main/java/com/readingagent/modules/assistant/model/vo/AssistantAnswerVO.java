package com.readingagent.modules.assistant.model.vo;

import java.util.List;
import java.util.UUID;

public record AssistantAnswerVO(
        Long sessionId,
        UUID requestId,
        String answer,
        List<AssistantCitationVO> citations,
        List<AssistantActionVO> actions) {
}
