package com.readingagent.modules.assistant.agent;

import com.readingagent.modules.assistant.model.AssistantContext;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.ToolResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class AssistantSkillLabels {
    static final int MAX_EVIDENCE = AssistantSkill.MAX_EVIDENCE;

    private AssistantSkillLabels() {
    }

    /** Dedupe across tools and number each kind separately: N1.., R1.., C1... */
    public static AssistantContext label(List<ToolResult> results) {
        Map<String, EvidenceItem> unique = new LinkedHashMap<>();
        List<String> facts = new ArrayList<>();
        for (ToolResult result : results) {
            facts.addAll(result.facts());
            for (EvidenceItem item : result.evidence()) {
                String key = item.type() + ":" + switch (item.type()) {
                    case NOTE -> item.noteId();
                    case REFLECTION -> item.reflectionId();
                    case PASSAGE -> item.chunkId();
                };
                if (unique.size() < MAX_EVIDENCE) unique.putIfAbsent(key, item);
            }
        }
        int notes = 0;
        int reflections = 0;
        int passages = 0;
        List<EvidenceItem> labelled = new ArrayList<>();
        for (EvidenceItem item : unique.values()) {
            String label = switch (item.type()) {
                case NOTE -> "N" + ++notes;
                case REFLECTION -> "R" + ++reflections;
                case PASSAGE -> "C" + ++passages;
            };
            labelled.add(new EvidenceItem(label, item.type(), item.noteId(), item.reflectionId(), item.chunkId(),
                    item.bookId(), item.bookTitle(), item.chapterTitle(), item.text(), item.cfi(), item.spineIndex()));
        }
        return new AssistantContext(List.copyOf(labelled), List.copyOf(facts));
    }
}
