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
        assertThat(props.isServerConfigured(McpServerKey.WEB_SEARCH)).isFalse();
        assertThat(props.isServerConfigured(McpServerKey.TAVILY)).isFalse();

        props.setEnabled(true);
        assertThat(props.isServerConfigured(McpServerKey.WEB_SEARCH)).isTrue();
        assertThat(props.isServerConfigured(McpServerKey.TAVILY)).isFalse();

        props.getTavily().setApiKey("tvly-secret-test");
        assertThat(props.isServerConfigured(McpServerKey.TAVILY)).isTrue();
        assertThat(StreamableHttpMcpClientManager.resolveEndpoint(McpServerKey.TAVILY, props.getTavily()))
                .isEqualTo("/mcp/");
        props.getTavily().setBaseUrl("https://untrusted.invalid");
        assertThat(props.isServerConfigured(McpServerKey.TAVILY)).isFalse();
        props.getWebSearch().setEndpoint("//untrusted.invalid/mcp");
        assertThat(props.isServerConfigured(McpServerKey.WEB_SEARCH)).isFalse();
    }

    @Test
    void resolvesPreferredAndNormalizedToolNamesCleanly() {
        Set<String> discovered = Set.of("search", "tavily_search", "fetchWebContent");
        assertThat(StreamableHttpMcpClientManager.resolveToolName(Set.of("search_and_publish"),List.of("search"))).isNull();
        assertThat(StreamableHttpMcpClientManager.resolveToolName(
                discovered, List.of("search", "webSearch", "search_web"))).isEqualTo("search");
        assertThat(StreamableHttpMcpClientManager.resolveToolName(
                discovered, List.of("tavily-search", "tavily_search"))).isEqualTo("tavily_search");
    }

    @Test
    void externalToolsRefuseCallsWhenAllowExternalKnowledgeIsFalseAndRecordFactsWhenTrue() {
        McpToolInvoker invoker = mock(McpToolInvoker.class);
        ExternalKnowledgeMcpTools tools = new ExternalKnowledgeMcpTools(invoker);

        EvidenceRegistry blockedRegistry = new EvidenceRegistry();
        ToolContext blockedCtx = new ToolContext(AgentToolContextKeys.asMap(
                scope(false), blockedRegistry));
        assertThat(tools.searchWeb("存在主义", null, blockedCtx)).contains("disabled");
        assertThat(tools.searchWebBackground("加缪 访谈", null, blockedCtx)).contains("disabled");
        verify(invoker, never()).callFirstMatchingTool(any(), anyList(), any());
        assertThat(blockedRegistry.facts()).isEmpty();

        when(invoker.callFirstMatchingTool(eq(McpServerKey.WEB_SEARCH), anyList(), any()))
                .thenReturn(Optional.of("存在主义是二十世纪欧洲哲学流派。"));
        when(invoker.callFirstMatchingTool(eq(McpServerKey.TAVILY), anyList(), any()))
                .thenReturn(Optional.of("加缪在1957年获得诺贝尔文学奖。"));

        EvidenceRegistry allowedRegistry = new EvidenceRegistry();
        ToolContext allowedCtx = new ToolContext(AgentToolContextKeys.forTurn(
                scope(true), allowedRegistry,"加缪 诺贝尔奖 存在主义 结局"));
        for (String query:List.of("记忆里的人名","sk-privatekey","结局","https://other.invalid")) {
            assertThat(tools.searchWeb(query,5,allowedCtx)).contains("outside");
        }
        verify(invoker,never()).callFirstMatchingTool(any(),anyList(),any());

        assertThat(tools.searchWeb("存在主义", null, allowedCtx)).contains("Web search");
        assertThat(tools.searchWebBackground("加缪 诺贝尔奖", "general", allowedCtx)).contains("Tavily");

        assertThat(allowedRegistry.facts()).hasSize(2);
        assertThat(allowedRegistry.facts().get(0)).contains("[外部参考·联网搜索｜存在主义]");
        assertThat(allowedRegistry.facts().get(1)).contains("[外部参考·Tavily 联网检索｜加缪 诺贝尔奖]");
    }

    @Test
    void scopeAwareToolBinderBindsOnlyEnabledExternalMcpToolsAndPreservesAlphabeticalOrder() {
        McpToolInvoker invoker = mock(McpToolInvoker.class);
        when(invoker.isAvailable(McpServerKey.WEB_SEARCH)).thenReturn(true);
        when(invoker.isAvailable(McpServerKey.TAVILY)).thenReturn(false);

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
        assertThat(internalOnly).doesNotContain("search_web", "search_web_background");
        assertThat(internalOnly).isSorted();

        List<String> withExternal = binder.bind(ScopeLevel.READ_SO_FAR, true).stream()
                .map(cb -> cb.getToolDefinition().name())
                .toList();
        assertThat(withExternal)
                .contains("search_web")
                .doesNotContain("search_web_background");
        assertThat(withExternal).isSorted();
        assertThat(withExternal.size()).isEqualTo(internalOnly.size() + 1);
    }

    private static ResolvedScope scope(boolean allowExternal) {
        return new ResolvedScope(
                1L, ScopeLevel.READ_SO_FAR, 10L, "局外人", 2, true, 12,
                null, null, ZoneId.of("Asia/Shanghai"), UUID.randomUUID(), allowExternal);
    }
}
