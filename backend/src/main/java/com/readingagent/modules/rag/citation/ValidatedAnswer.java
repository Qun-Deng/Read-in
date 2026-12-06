package com.readingagent.modules.rag.citation;

import com.readingagent.modules.rag.context.ContextCitation;
import java.util.List;

public record ValidatedAnswer(String text, List<ContextCitation> citations) {
}
