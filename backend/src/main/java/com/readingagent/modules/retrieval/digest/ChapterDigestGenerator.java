package com.readingagent.modules.retrieval.digest;

import com.readingagent.modules.pipeline.parser.SectionRole;
import java.util.List;
import java.util.Map;

/**
 * Generates concise L1 chapter digests and key entity lists for a batch of chapters.
 */
public interface ChapterDigestGenerator {

    record ChapterSource(
            int spineIndex,
            String chapterTitle,
            SectionRole sectionRole,
            String content,
            int charCount) {
    }

    record GeneratedDigest(
            int spineIndex,
            String summary,
            List<String> keyEntities) {
    }

    /**
     * Generates digests for the supplied chapter batch, returning results keyed by {@code spineIndex}.
     */
    Map<Integer, GeneratedDigest> generateBatch(String bookTitle, List<ChapterSource> chapters);
}
