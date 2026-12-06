package com.readingagent.modules.chat.model.vo;

import java.util.List;
import java.util.UUID;

public record GroundedAnswerVO(
        Long sessionId,
        UUID requestId,
        String answer,
        List<ChatCitationVO> citations) {
}
