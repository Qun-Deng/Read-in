package com.readingagent.modules.readingagent.mcp;

import com.readingagent.modules.assistant.tool.ConceptGraphTool;
import com.readingagent.modules.assistant.tool.LibraryNoteSearchTool;
import com.readingagent.modules.assistant.tool.ReadingOverviewTool;
import com.readingagent.modules.rag.service.RagRetrievalService;
import com.readingagent.modules.readingagent.context.EvidenceRegistry;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import com.readingagent.modules.readingagent.tool.AgentToolContextKeys;
import com.readingagent.modules.readingagent.tool.ReaderActionProposalTools;
import com.readingagent.modules.readingagent.tool.ReaderKnowledgeTools;
import com.readingagent.modules.readingagent.tool.ReadingRetrievalTools;
import com.readingagent.modules.readingagent.tool.ScopeAwareToolBinder;
import com.readingagent.modules.retrieval.digest.ChapterDigestService;
import com.readingagent.modules.retrieval.service.LibraryPassageRetrievalService;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ExternalKnowledgeMcpTest {

    @Test
    void propertiesGateAllServersOnMasterSwitchAndRequireApiKeyForTavily() {
        ExternalMcpProperties props = new ExternalMcpProperties();
        assertThat(props.isServerConfigured(McpServerKey.WIKIPEDIA)).isFalse();
        assertThat(props.isServerConfigured(McpServerKey.TAVILY)).isFalse();
        assertThat(props.isServerConfigured(McpServerKey.OPEN_LIBRARY)).isFalse();

        props.setEnabled(true);
        assertThat(props.isServerConfigured(McpServerKey.WIKIPEDIA)).isTrue();
        assertThat(props.isServerConfigured(McpServerKey.OPEN_LIBRARY)).isTrue();
        assertThat(props.isServerConfigured(McpServerKey.TAVILY)).isFalse();

        props.getTavily().setApiKey("tvly-secret-test");
        assertThat(props.isServerConfigured(McpServerKey.TAVILY)).isTrue();
        assertThat(StreamableHttpMcpClientManager.resolveEndpoint(McpServerKey.TAVILY, props.getTavily()))
                .isEqualTo("/mcp/?tavilyApiKey=tvly-secret-test");
    }

    @Test
    void resolvesPreferredAndNormalizedToolNamesCleanly() {
        Set<String> discovered = Set.of("wikipedia_search_articles", "tavily_search", "openlibrary_search_books");
        assertThat(StreamableHttpMcpClientManager.resolveToolName(
                discovered, List.of("tavily-search", "tavily_search"))).isEqualTo("tavily_search");
        assertThat(StreamableHttpMcpClientManager.resolveToolName(
                discovered, List.of("wikipedia_search_articles"))).isEqualTo("wikipedia_search_articles");
        assertThat(StreamableHttpMcpClientManager.resolveToolName(
                discovered, List.of("openlibrary_search_books"))).isEqualTo("openlibrary_search_books");
    }

    @Test
    void externalToolsRefuseCallsWhenAllowExternalKnowledgeIsFalseAndRecordFactsWhenTrue() {
        McpToolInvoker invoker = mock(McpToolInvoker.class);
        ExternalKnowledgeMcpTools tools = new ExternalKnowledgeMcpTools(invoker);

        EvidenceRegistry blockedRegistry = new EvidenceRegistry();
        ToolContext blockedCtx = new ToolContext(AgentToolContextKeys.asMap(
                scope(false), blockedRegistry));
        assertThat(tools.lookupWikipedia("存在主义", null, blockedCtx)).contains("disabled");
        assertThat(tools.searchWebBackground("加缪 访谈", null, blockedCtx)).contains("disabled");
        assertThat(tools.lookupOpenLibrary("Albert Camus", "AUTHORS", blockedCtx)).contains("disabled");
        verify(invoker, never()).callFirstMatchingTool(any(), anyList(), any());
        assertThat(blockedRegistry.facts()).isEmpty();

        when(invoker.callFirstMatchingTool(eq(McpServerKey.WIKIPEDIA), anyList(), any()))
                .thenReturn(Optional.of("存在主义是二十世纪欧洲哲学流派。"));
        when(invoker.callFirstMatchingTool(eq(McpServerKey.TAVILY), anyList(), any()))
                .thenReturn(Optional.of("加缪在1957年获得诺贝尔文学奖。"));
        when(invoker.callFirstMatchingTool(eq(McpServerKey.OPEN_LIBRARY), anyList(), any()))
                .thenReturn(Optional.of("Works: L'Étranger, La Peste, Le Mythe de Sisyphe."));

        EvidenceRegistry allowedRegistry = new EvidenceRegistry();
        ToolContext allowedCtx = new ToolContext(AgentToolContextKeys.asMap(
                scope(true), allowedRegistry));

        assertThat(tools.lookupWikipedia("存在主义", null, allowedCtx)).contains("Wikipedia");
        assertThat(tools.searchWebBackground("加缪 诺贝尔奖", "general", allowedCtx)).contains("Tavily");
        assertThat(tools.lookupOpenLibrary("Albert Camus", "AUTHORS", allowedCtx)).contains("Open Library");

        assertThat(allowedRegistry.facts()).hasSize(3);
        assertThat(allowedRegistry.facts().get(0)).contains("[外部参考·Wikipedia｜存在主义]");
        assertThat(allowedRegistry.facts().get(1)).contains("[外部参考·Tavily 联网检索｜加缪 诺贝尔奖]");
        assertThat(allowedRegistry.facts().get(2)).contains("[外部参考·Open Library｜Albert Camus]");
    }

    @Test
    void scopeAwareToolBinderBindsOnlyEnabledExternalMcpToolsAndPreservesAlphabeticalOrder() {
        McpToolInvoker invoker = mock(McpToolInvoker.class);
        when(invoker.isAvailable(McpServerKey.WIKIPEDIA)).thenReturn(true);
        when(invoker.isAvailable(McpServerKey.TAVILY)).thenReturn(false);
        when(invoker.isAvailable(McpServerKey.OPEN_LIBRARY)).thenReturn(true);

        ReadingRetrievalTools retrieval = new ReadingRetrievalTools(
                mock(RagRetrievalService.class),
                mock(LibraryPassageRetrievalService.class),
                mock(ChapterDigestService.class),
                mock(JdbcTemplate.class));
        ReaderKnowledgeTools knowledge = new ReaderKnowledgeTools(
                mock(LibraryNoteSearchTool.class),
                mock(ConceptGraphTool.class),
                mock(ReadingOverviewTool.class),
                mock(JdbcTemplate.class));
        ReaderActionProposalTools actions = new ReaderActionProposalTools(
                mock(JdbcTemplate.class), Optional.empty());
        ExternalKnowledgeMcpTools externalTools = new ExternalKnowledgeMcpTools(invoker);

        ScopeAwareToolBinder binder = new ScopeAwareToolBinder(
                retrieval, knowledge, actions, Optional.of(externalTools), Optional.of(invoker));

        List<String> internalOnly = binder.bind(ScopeLevel.READ_SO_FAR, false).stream()
                .map(cb -> cb.getToolDefinition().name())
                .toList();
        assertThat(internalOnly).doesNotContain("lookup_wikipedia", "search_web_background", "lookup_open_library");
        assertThat(internalOnly).isSorted();

        List<String> withExternal = binder.bind(ScopeLevel.READ_SO_FAR, true).stream()
                .map(cb -> cb.getToolDefinition().name())
                .toList();
        assertThat(withExternal)
                .contains("lookup_wikipedia", "lookup_open_library")
                .doesNotContain("search_web_background");
        assertThat(withExternal).isSorted();
        assertThat(withExternal.size()).isEqualTo(internalOnly.size() + 2);
    }

    private static ResolvedScope scope(boolean allowExternal) {
        return new ResolvedScope(
                1L, ScopeLevel.READ_SO_FAR, 10L, "局外人", 2, true, 12,
                null, null, ZoneId.of("Asia/Shanghai"), UUID.randomUUID(), allowExternal);
    }
}
