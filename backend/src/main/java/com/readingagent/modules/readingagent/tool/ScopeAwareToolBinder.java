package com.readingagent.modules.readingagent.tool;

import com.readingagent.modules.readingagent.model.ScopeLevel;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

/**
 * Scope-aware dynamic tool binder enforcing two invariants:
 * <ol>
 *   <li>Every scope binds strictly &le; 6 active tools to prevent schema bloat and tool mis-selection.</li>
 *   <li>Tool definitions are emitted in deterministic alphabetical order so L0 Provider KV Prefix Cache
 *       remains byte-identical across turns within the same scope.</li>
 * </ol>
 */
@Component
public class ScopeAwareToolBinder {
    public static final int MAX_TOOLS_PER_SCOPE = 6;

    private static final Map<ScopeLevel, Set<String>> SCOPE_TOOL_NAMES = Map.of(
            ScopeLevel.SELECTION, Set.of(
                    "search_passages",
                    "read_chapter",
                    "search_notes_and_reflections",
                    "propose_note_or_reflection"),
            ScopeLevel.CHAPTER, Set.of(
                    "search_passages",
                    "read_chapter",
                    "get_book_outline",
                    "search_notes_and_reflections",
                    "explore_knowledge_graph",
                    "propose_note_or_reflection"),
            ScopeLevel.READ_SO_FAR, Set.of(
                    "search_passages",
                    "read_chapter",
                    "get_book_outline",
                    "search_notes_and_reflections",
                    "explore_knowledge_graph",
                    "propose_note_or_reflection"),
            ScopeLevel.WHOLE_BOOK, Set.of(
                    "search_passages",
                    "get_book_outline",
                    "search_notes_and_reflections",
                    "explore_knowledge_graph",
                    "propose_note_or_reflection",
                    "propose_graph_link"),
            ScopeLevel.LIBRARY, Set.of(
                    "search_passages",
                    "search_notes_and_reflections",
                    "explore_knowledge_graph",
                    "get_reading_state",
                    "propose_graph_link",
                    "propose_plan_adjustment"));

    private final Map<String, ToolCallback> callbacksByName;

    public ScopeAwareToolBinder(
            ReadingRetrievalTools retrievalTools,
            ReaderKnowledgeTools knowledgeTools,
            ReaderActionProposalTools actionProposalTools) {
        Map<String, ToolCallback> map = new LinkedHashMap<>();
        for (ToolCallback callback : ToolCallbacks.from(retrievalTools, knowledgeTools, actionProposalTools)) {
            map.put(callback.getToolDefinition().name(), callback);
        }
        this.callbacksByName = Map.copyOf(map);
    }

    public List<ToolCallback> bind(ScopeLevel level) {
        ScopeLevel effective = level == null ? ScopeLevel.LIBRARY : level;
        Set<String> allowed = SCOPE_TOOL_NAMES.getOrDefault(effective, SCOPE_TOOL_NAMES.get(ScopeLevel.LIBRARY));
        List<ToolCallback> bound = allowed.stream()
                .map(callbacksByName::get)
                .filter(cb -> cb != null)
                .sorted(Comparator.comparing(cb -> cb.getToolDefinition().name()))
                .toList();
        if (bound.size() > MAX_TOOLS_PER_SCOPE) {
            throw new IllegalStateException("Scope " + effective + " exceeded max tool count " + MAX_TOOLS_PER_SCOPE);
        }
        return bound;
    }

    public Map<String, ToolCallback> bindMap(ScopeLevel level) {
        Map<String, ToolCallback> map = new LinkedHashMap<>();
        for (ToolCallback callback : bind(level)) {
            map.put(callback.getToolDefinition().name(), callback);
        }
        return Map.copyOf(map);
    }

    public int totalRegisteredTools() {
        return callbacksByName.size();
    }
}
