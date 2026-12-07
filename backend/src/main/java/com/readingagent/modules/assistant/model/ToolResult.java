package com.readingagent.modules.assistant.model;

import java.util.List;

public record ToolResult(List<EvidenceItem> evidence, List<String> facts) {
    public static ToolResult empty() {
        return new ToolResult(List.of(), List.of());
    }
}
