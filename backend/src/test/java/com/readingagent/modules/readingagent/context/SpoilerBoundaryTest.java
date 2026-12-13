package com.readingagent.modules.readingagent.context;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.assistant.model.ToolResult;
import com.readingagent.modules.assistant.tool.ConceptGraphTool;
import com.readingagent.modules.assistant.tool.LibraryNoteSearchTool;
import com.readingagent.modules.assistant.tool.ReadingOverviewTool;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import com.readingagent.modules.readingagent.tool.AgentToolContextKeys;
import com.readingagent.modules.readingagent.tool.ReaderKnowledgeTools;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SpoilerBoundaryTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static int nextNoteId = 1;

    @Test
    void resolvesSpineFromCfiAndRejectsFutureOrUnverifiableEvidence() {
        ResolvedScope guarded = scope(ScopeLevel.READ_SO_FAR, 10L, 5, true);

        assertThat(SpoilerBoundary.spineIndexFromCfi("epubcfi(/6/8[ch04]!/4/2/1:0)")).isEqualTo(4);
        assertThat(SpoilerBoundary.spineIndexFromCfi("not-a-cfi")).isNull();
        assertThat(SpoilerBoundary.allows(guarded, note("before", 10L, 4, null))).isTrue();
        assertThat(SpoilerBoundary.allows(guarded, note("current", 10L, 5, null))).isFalse();
        assertThat(SpoilerBoundary.allows(scope(ScopeLevel.READ_SO_FAR, 10L, null, true),
                note("unknown progress", 10L, 1, null))).isFalse();
        assertThat(SpoilerBoundary.allows(guarded, note("future", 10L, 6, null))).isFalse();
        assertThat(SpoilerBoundary.allows(guarded, note("future-cfi", 10L, null, "epubcfi(/6/32!/4/2/1:0)"))).isFalse();
        assertThat(SpoilerBoundary.allows(guarded, note("unknown", 10L, null, null))).isFalse();
        assertThat(SpoilerBoundary.allows(guarded, note("other-book", 11L, 2, null))).isFalse();
        assertThat(SpoilerBoundary.allows(scope(ScopeLevel.LIBRARY, null, null, false),
                note("library", 11L, 99, null))).isTrue();
    }

    @Test
    void guardedGraphTurnDropsFutureEvidenceAndUnverifiableFacts() {
        EvidenceItem before = note("before the reader", 10L, null, "epubcfi(/6/8!/4/2/1:0)");
        EvidenceItem future = note("a later reveal", 10L, null, "epubcfi(/6/32!/4/2/1:0)");
        ConceptGraphTool graph = mock(ConceptGraphTool.class);
        when(graph.execute(any())).thenReturn(new ToolResult(
                List.of(before, future),
                List.of("future fact about the ending")));
        ReaderKnowledgeTools tools = new ReaderKnowledgeTools(
                mock(LibraryNoteSearchTool.class), graph, mock(ReadingOverviewTool.class), mock(JdbcTemplate.class));
        EvidenceRegistry registry = new EvidenceRegistry();
        ToolContext context = new ToolContext(AgentToolContextKeys.asMap(
                scope(ScopeLevel.READ_SO_FAR, 10L, 5, true), registry));

        String output = tools.exploreKnowledgeGraph("", context);

        assertThat(output).contains("in-bound evidence").doesNotContain("future fact about the ending");
        assertThat(registry.facts()).isEmpty();
        assertThat(registry.allEvidence()).extracting(EvidenceItem::text).containsExactly("before the reader");
    }

    @Test
    void contextBuilderHydratesOnlyInBoundEvidence() {
        EvidenceRegistry registry = new EvidenceRegistry();
        registry.registerItem(note("before the reader", 10L, 4, null));
        registry.registerItem(note("a later reveal", 10L, 9, null));
        ResolvedScope scope = scope(ScopeLevel.READ_SO_FAR, 10L, 5, true);
        GranularContextAssembler assembler = new GranularContextAssembler(new ObjectMapper());

        PromptEnvelope envelope = assembler.assemble(
                scope, "这个人是谁？", null, List.of(), registry, null, null, null, List.of());

        assertThat(envelope.dynamicUserPrompt()).contains("before the reader")
                .doesNotContain("a later reveal");
        assertThat(envelope.hydratedEvidence()).extracting(EvidenceItem::text)
                .containsExactly("before the reader");
    }

    private static ResolvedScope scope(ScopeLevel level, Long bookId, Integer spine, boolean guard) {
        return new ResolvedScope(
                7L, level, bookId, "局外人", spine, guard, null, null, null, ZONE, UUID.randomUUID());
    }

    private static EvidenceItem note(String text, Long bookId, Integer spine, String cfi) {
        return new EvidenceItem(
                null, EvidenceType.NOTE, (long) nextNoteId++, null, null,
                bookId, "局外人", "第三章", text, cfi, spine);
    }
}
