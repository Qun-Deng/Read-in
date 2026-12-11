package com.readingagent.modules.retrieval.digest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.pipeline.parser.SectionRole;
import com.readingagent.modules.retrieval.digest.ChapterDigestGenerator.ChapterSource;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ChapterDigestUnitTest {

    @Test
    void deterministicFallbackProducesNonBlankSummaryWhenLlmUnavailable() {
        SpringAiChapterDigestGenerator generator = new SpringAiChapterDigestGenerator(
                Optional.empty(), new ObjectMapper(), true, 1000L);
        ChapterSource ch1 = new ChapterSource(1, "第一章", SectionRole.BODY,
                "今天妈妈死了。也许是昨天，我不知道。我收到养老院的一封电报。", 30);
        ChapterSource ch2 = new ChapterSource(2, "", SectionRole.BODY, "", 0);

        var result = generator.generateBatch("局外人", List.of(ch1, ch2));

        assertThat(result).containsKeys(1, 2);
        assertThat(result.get(1).summary()).contains("第一章").contains("今天妈妈死了");
        assertThat(result.get(2).summary()).isNotBlank();
    }

    @Test
    void sampleExcerptPreservesHeadMiddleAndTailForLongChapters() {
        String longText = "A".repeat(2000) + "MIDDLE_MARKER" + "B".repeat(2000) + "TAIL_MARKER";
        String excerpt = SpringAiChapterDigestGenerator.sampleExcerpt(longText);

        assertThat(excerpt).startsWith("AAAA");
        assertThat(excerpt).contains("MIDDLE_MARKER");
        assertThat(excerpt).endsWith("TAIL_MARKER");
        assertThat(excerpt.length()).isLessThan(3100);
    }

    @Test
    void partitionBatchesRespectsChapterAndCharCaps() {
        ChapterDigestService service = new ChapterDigestService(
                mock(JdbcTemplate.class),
                mock(ChapterDigestRepository.class),
                mock(ChapterDigestGenerator.class),
                4000,
                2);
        List<ChapterSource> chapters = List.of(
                new ChapterSource(1, "Ch1", SectionRole.BODY, "x".repeat(1500), 1500),
                new ChapterSource(2, "Ch2", SectionRole.BODY, "x".repeat(1500), 1500),
                new ChapterSource(3, "Ch3", SectionRole.BODY, "x".repeat(2500), 2500),
                new ChapterSource(4, "Ch4", SectionRole.BODY, "x".repeat(2500), 2500));

        var batches = service.partitionBatches(chapters);

        assertThat(batches).hasSize(3);
        assertThat(batches.get(0)).extracting(ChapterSource::spineIndex).containsExactly(1, 2);
        assertThat(batches.get(1)).extracting(ChapterSource::spineIndex).containsExactly(3);
        assertThat(batches.get(2)).extracting(ChapterSource::spineIndex).containsExactly(4);
    }

    @Test
    void contentHashChangesWhenTitleRoleOrContentChanges() {
        ChapterSource base = new ChapterSource(1, "第一章", SectionRole.BODY, "正文内容", 4);
        ChapterSource same = new ChapterSource(1, "第一章", SectionRole.BODY, "正文内容", 4);
        ChapterSource diffContent = new ChapterSource(1, "第一章", SectionRole.BODY, "正文内容修订", 6);
        ChapterSource diffRole = new ChapterSource(1, "第一章", SectionRole.FRONT_MATTER, "正文内容", 4);

        String h1 = ChapterDigestService.computeContentHash(base);
        assertThat(h1).hasSize(64).isEqualTo(ChapterDigestService.computeContentHash(same));
        assertThat(h1).isNotEqualTo(ChapterDigestService.computeContentHash(diffContent));
        assertThat(h1).isNotEqualTo(ChapterDigestService.computeContentHash(diffRole));
    }
}
