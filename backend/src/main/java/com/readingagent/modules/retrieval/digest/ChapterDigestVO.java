package com.readingagent.modules.retrieval.digest;

import com.readingagent.modules.pipeline.parser.SectionRole;
import java.util.List;

/**
 * L1 chapter synopsis cached permanently in {@code book_chapter_digests} by chapter content hash.
 */
public record ChapterDigestVO(
        long bookId,
        int spineIndex,
        String chapterTitle,
        SectionRole sectionRole,
        String contentHash,
        String summary,
        List<String> keyEntities,
        int charCount) {
}
