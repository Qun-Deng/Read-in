package com.readingagent.modules.assistant;

import static org.assertj.core.api.Assertions.assertThat;

import com.readingagent.modules.assistant.agent.AssistantSkillLabels;
import com.readingagent.modules.assistant.agent.CitationFilter;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.assistant.model.ToolResult;
import com.readingagent.modules.assistant.tool.TextSimilarity;
import java.util.List;
import org.junit.jupiter.api.Test;

class AssistantAgentTest {
    private static EvidenceItem note(long id) {
        return new EvidenceItem(null, EvidenceType.NOTE, id, null, null, 1L, "B", null, "text " + id, null, null);
    }

    private static EvidenceItem passage(long id) {
        return new EvidenceItem(null, EvidenceType.PASSAGE, null, null, id, 1L, "B", null, "p " + id, null, 3);
    }

    @Test
    void labelsEachKindSeparatelyAndDropsDuplicates() {
        var context = AssistantSkillLabels.label(List.of(
                new ToolResult(List.of(note(5), passage(9)), List.of("fact a")),
                new ToolResult(List.of(note(5), note(6)), List.of("fact b"))));
        assertThat(context.evidence()).extracting(EvidenceItem::label).containsExactly("N1", "C1", "N2");
        assertThat(context.evidence()).extracting(EvidenceItem::noteId).containsExactly(5L, null, 6L);
        assertThat(context.facts()).containsExactly("fact a", "fact b");
    }

    @Test
    void keepsOnlyCitationsThatPointAtEvidence() {
        var evidence = AssistantSkillLabels.label(List.of(new ToolResult(List.of(note(1), passage(2)), List.of())))
                .evidence();
        var result = CitationFilter.apply("甲[N1]乙[C1][N1]丙[R4]丁[X1]", evidence);
        assertThat(result.text()).isEqualTo("甲[N1]乙[C1][N1]丙丁[X1]");
        assertThat(result.cited()).extracting(EvidenceItem::label).containsExactly("N1", "C1");
    }

    @Test
    void ranksTextByContainment() {
        assertThat(TextSimilarity.score("孤独", "独自飞行是一种孤独的体验")).isEqualTo(1.0);
        assertThat(TextSimilarity.score("孤独的旅人", "城市的记忆")).isLessThan(0.3);
        assertThat(TextSimilarity.score("", "anything")).isZero();
    }
}
