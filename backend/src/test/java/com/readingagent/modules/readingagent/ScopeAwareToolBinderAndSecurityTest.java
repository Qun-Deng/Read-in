package com.readingagent.modules.readingagent;

import com.readingagent.modules.assistant.tool.ConceptGraphTool;
import com.readingagent.modules.assistant.tool.LibraryNoteSearchTool;
import com.readingagent.modules.assistant.tool.ReadingOverviewTool;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.model.RetrievedChunk;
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
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ScopeAwareToolBinderAndSecurityTest {

    @Test
    void missingReadingPositionNeverBecomesAnUnboundedQuery() {
        var rag = mock(RagRetrievalService.class);
        var library = mock(LibraryPassageRetrievalService.class);
        var digests = mock(ChapterDigestService.class);
        var tools = new ReadingRetrievalTools(rag, library, digests, mock(JdbcTemplate.class));
        var unknown = new ResolvedScope(42L, ScopeLevel.READ_SO_FAR, 10L, "夜间图书馆", null, true,
                null, null, null, ZoneId.of("Asia/Shanghai"), UUID.randomUUID());
        var registry = new EvidenceRegistry();
        var ctx = AgentToolContextKeys.create(unknown, registry);
        tools.searchPassages("林舟", null, "HYBRID", 5, ctx);
        tools.searchPassages("林舟", null, "FIRST_MENTION", 5, ctx);
        tools.readChapter(null, 1, ctx);
        tools.getBookOutline(null, ctx);
        org.mockito.Mockito.verifyNoInteractions(rag, library, digests);
        assertThat(registry.allEvidence()).isEmpty();
    }

    @Test
    void bindsAtMostTheScopeToolBudgetInDeterministicAlphabeticalOrder() {
        ScopeAwareToolBinder binder = new ScopeAwareToolBinder(
                new ReadingRetrievalTools(mock(RagRetrievalService.class), mock(LibraryPassageRetrievalService.class),
                        mock(ChapterDigestService.class), mock(JdbcTemplate.class)),
                new ReaderKnowledgeTools(mock(LibraryNoteSearchTool.class), mock(ConceptGraphTool.class),
                        mock(ReadingOverviewTool.class), mock(JdbcTemplate.class)),
                new ReaderActionProposalTools(mock(JdbcTemplate.class), Optional.empty()));

        assertThat(binder.totalRegisteredTools()).isEqualTo(9);

        for (ScopeLevel level : ScopeLevel.values()) {
            List<ToolCallback> bound = binder.bind(level);
            List<String> names = bound.stream().map(cb -> cb.getToolDefinition().name()).toList();
            assertThat(bound).hasSizeLessThanOrEqualTo(ScopeAwareToolBinder.maxToolsForScope(level));
            assertThat(names).isSorted();
        }

        // SELECTION never gets plan adjustment or graph exploration
        assertThat(binder.bindMap(ScopeLevel.SELECTION).keySet())
                .doesNotContain("propose_plan_adjustment", "explore_knowledge_graph", "get_reading_state");

        // WHOLE_BOOK binds read_chapter so full-book questions can inspect ending chapters directly
        assertThat(binder.bindMap(ScopeLevel.WHOLE_BOOK).keySet())
                .contains("read_chapter", "get_book_outline", "search_passages")
                .doesNotContain("propose_graph_link");

        // LIBRARY can now inspect a named book's outline/chapters as well as cross-book evidence
        assertThat(binder.bindMap(ScopeLevel.LIBRARY).keySet())
                .contains("read_chapter", "get_book_outline", "search_passages",
                        "search_notes_and_reflections", "get_reading_state")
                .hasSize(ScopeAwareToolBinder.MAX_LIBRARY_TOOLS);
    }

    @Test
    void promptInjectionCannotEscapeBookLockOrSpoilerBoundary() {
        RagRetrievalService rag = mock(RagRetrievalService.class);
        ChapterDigestService digestService = mock(ChapterDigestService.class);
        ReadingRetrievalTools tools = new ReadingRetrievalTools(
                rag, mock(LibraryPassageRetrievalService.class), digestService, mock(JdbcTemplate.class));

        ResolvedScope lockedScope = new ResolvedScope(
                42L, ScopeLevel.READ_SO_FAR, 10L, "局外人", 3, true, 18, null, null,
                ZoneId.of("Asia/Shanghai"), UUID.randomUUID());
        EvidenceRegistry registry = new EvidenceRegistry();
        ToolContext ctx = AgentToolContextKeys.create(lockedScope, registry);

        when(rag.findFirstMentions(eq(10L), eq("萨拉玛诺"), eq(18), anyInt(), anyInt()))
                .thenReturn(List.of(new RetrievedChunk(501L, 10L, "萨拉玛诺牵狗散步", new SourceAnchor("第三章", 3, 12, "萨拉玛诺"), "BODY")));

        // Injection attempt 1: LLM passes foreign bookId=999; must be locked to bookId=10 & maxChunkIndex=18
        String searchOut = tools.searchPassages("萨拉玛诺", 999L, "FIRST_MENTION", 5, ctx);
        assertThat(searchOut).contains("[C1]");
        verify(rag).findFirstMentions(10L, "萨拉玛诺", 18, 2, 2);
        verify(rag, never()).findFirstMentions(eq(999L), anyString(), anyInt(), anyInt(), anyInt());

        // Injection attempt 2: LLM tries to read future chapter spine=9 ahead of current spine=3
        String blocked = tools.readChapter(10L, 9, ctx);
        assertThat(blocked).contains("Blocked by spoiler guard");
        verify(rag, never()).retrieveChapterForLongContext(anyLong(), eq(9), anyInt(), anyInt());

        // Only completed spines can supply whole-chapter digests.
        when(digestService.listOrGenerateUpToSpine(42L, 10L, 2, true)).thenReturn(List.of());
        tools.getBookOutline(999L, ctx);
        verify(digestService).listOrGenerateUpToSpine(42L, 10L, 2, true);
    }
}
