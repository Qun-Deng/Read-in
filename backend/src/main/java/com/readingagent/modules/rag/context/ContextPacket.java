package com.readingagent.modules.rag.context;

import java.util.List;

public record ContextPacket(
        String systemPrompt,
        String userPrompt,
        List<ContextCitation> citations,
        ContextSnapshot snapshot) {
}
