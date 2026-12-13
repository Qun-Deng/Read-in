package com.readingagent.modules.readingagent.tool;

import com.readingagent.modules.readingagent.mcp.ExternalKnowledgeMcpTools;
import com.readingagent.modules.readingagent.mcp.McpServerKey;
import com.readingagent.modules.readingagent.mcp.McpToolInvoker;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Scope-aware dynamic tool binder enforcing two invariants:
 * <ol>
 *   <li>Every book-locked scope binds strictly &le; 6 internal tools; LIBRARY may bind up to 8
 *       so it can both read chapter text/outlines and keep cross-book retrieval and actions.
 *       Up to 3 curated external MCP tools are added only when explicitly enabled by the reader
 *       via {@code allowExternalKnowledge=true}.</li>
 *   <li>Tool definitions are emitted in deterministic alphabetical order so L0 Provider KV Prefix Cache
 *       remains byte-identical across turns within the same scope.</li>
 * </ol>
 */
@Component
public class ScopeAwareToolBinder {
    public static final int MAX_TOOLS_PER_SCOPE = 6;
    public static final int MAX_LIBRARY_TOOLS = 8;
    public static final int MAX_EXTERNAL_MCP_TOOLS = 3;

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
                    "read_chapter",
                    "get_book_outline",
                    "search_notes_and_reflections",
                    "explore_knowledge_graph",
                    "propose_note_or_reflection"),
            ScopeLevel.LIBRARY, Set.of(
                    "search_passages",
                    "read_chapter",
                    "get_book_outline",
                    "search_notes_and_reflections",
                    "explore_knowledge_graph",
                    "get_reading_state",
                    "propose_graph_link",
                    "propose_plan_adjustment"));

    private final Map<String, ToolCallback> callbacksByName;
    private final Map<String, ToolCallback> externalCallbacksByName;
    private final McpToolInvoker mcpToolInvoker;

    public ScopeAwareToolBinder(
            ReadingRetrievalTools retrievalTools,
            ReaderKnowledgeTools knowledgeTools,
            ReaderActionProposalTools actionProposalTools) {
        this(retrievalTools, knowledgeTools, actionProposalTools, Optional.empty(), Optional.empty());
    }

    @Autowired
    public ScopeAwareToolBinder(
            ReadingRetrievalTools retrievalTools,
            ReaderKnowledgeTools knowledgeTools,
            ReaderActionProposalTools actionProposalTools,
            Optional<ExternalKnowledgeMcpTools> externalMcpTools,
            Optional<McpToolInvoker> mcpToolInvoker) {
        Map<String, ToolCallback> map = new LinkedHashMap<>();
        for (ToolCallback callback : ToolCallbacks.from(retrievalTools, knowledgeTools, actionProposalTools)) {
            map.put(callback.getToolDefinition().name(), callback);
        }
        this.callbacksByName = Map.copyOf(map);

        Map<String, ToolCallback> extMap = new LinkedHashMap<>();
        if (externalMcpTools != null && externalMcpTools.isPresent()) {
            for (ToolCallback callback : ToolCallbacks.from(externalMcpTools.get())) {
                extMap.put(callback.getToolDefinition().name(), callback);
            }
        }
        this.externalCallbacksByName = Map.copyOf(extMap);
        this.mcpToolInvoker = mcpToolInvoker == null ? null : mcpToolInvoker.orElse(null);
    }

    public List<ToolCallback> bind(ScopeLevel level) {
        return bind(level, false);
    }

    public List<ToolCallback> bind(ScopeLevel level, boolean allowExternalKnowledge) {
        ScopeLevel effective = level == null ? ScopeLevel.LIBRARY : level;
        Set<String> allowed = SCOPE_TOOL_NAMES.getOrDefault(effective, SCOPE_TOOL_NAMES.get(ScopeLevel.LIBRARY));
        List<ToolCallback> internalBound = allowed.stream()
                .map(callbacksByName::get)
                .filter(cb -> cb != null)
                .toList();
        if (internalBound.size() > maxToolsForScope(effective)) {
            throw new IllegalStateException("Scope " + effective + " exceeded max tool count "
                    + maxToolsForScope(effective));
        }

        Set<ToolCallback> combined = new LinkedHashSet<>(internalBound);
        if (allowExternalKnowledge && mcpToolInvoker != null && !externalCallbacksByName.isEmpty()) {
            int addedExternal = 0;
            for (McpServerKey server : McpServerKey.values()) {
                if (addedExternal >= MAX_EXTERNAL_MCP_TOOLS) {
                    break;
                }
                if (mcpToolInvoker.isAvailable(server)) {
                    ToolCallback callback = externalCallbacksByName.get(server.agentToolName());
                    if (callback != null) {
                        combined.add(callback);
                        addedExternal++;
                    }
                }
            }
        }
        return combined.stream()
                .sorted(Comparator.comparing(cb -> cb.getToolDefinition().name()))
                .toList();
    }

    public Map<String, ToolCallback> bindMap(ScopeLevel level) {
        return bindMap(level, false);
    }

    public Map<String, ToolCallback> bindMap(ScopeLevel level, boolean allowExternalKnowledge) {
        Map<String, ToolCallback> map = new LinkedHashMap<>();
        for (ToolCallback callback : bind(level, allowExternalKnowledge)) {
            map.put(callback.getToolDefinition().name(), callback);
        }
        return Map.copyOf(map);
    }

    public int totalRegisteredTools() {
        return callbacksByName.size() + externalCallbacksByName.size();
    }

    public static int maxToolsForScope(ScopeLevel level) {
        return level == ScopeLevel.LIBRARY ? MAX_LIBRARY_TOOLS : MAX_TOOLS_PER_SCOPE;
    }
}
