package com.readingagent.modules.assistant.model;

import java.util.List;

/** Everything the answer model may rely on: citable evidence plus uncited facts (overview, concepts). */
public record AssistantContext(List<EvidenceItem> evidence, List<String> facts) {
}
