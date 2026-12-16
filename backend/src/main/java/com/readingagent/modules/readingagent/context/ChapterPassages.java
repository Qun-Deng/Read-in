package com.readingagent.modules.readingagent.context;

import com.readingagent.modules.rag.model.RetrievedChunk;
import com.readingagent.modules.rag.service.RagRetrievalService;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Clip partial pages before matching, ranking or sampling a logical chapter. */
public final class ChapterPassages {
    private ChapterPassages() {}

    public static List<RetrievedChunk> read(RagRetrievalService rag, ResolvedScope scope,
                                            String query, boolean literal, int limit) {
        if (!scope.chapterOnly() || scope.hasNoVerifiedText()) return List.of();
        var chunks = rag.chapterWindow(scope.bookId(), scope.spineIndex(), scope.chapterStart(), scope.maxChunkIndex())
                .stream().map(hit -> SpoilerBoundary.visiblePassage(scope, hit)).filter(Objects::nonNull)
                .filter(hit -> !hit.content().isBlank()).toList();
        if (query == null) {
            if (chunks.size() <= limit) return chunks;
            var sample = new ArrayList<RetrievedChunk>();
            for (int i = 0; i < limit; i++) {
                sample.add(chunks.get(i * (chunks.size() - 1) / Math.max(1, limit - 1)));
            }
            return sample;
        }
        if (literal) {
            String term = query.toLowerCase(Locale.ROOT);
            return chunks.stream().filter(hit -> hit.content().toLowerCase(Locale.ROOT).contains(term))
                    .limit(limit).toList();
        }
        var rank = new PassageRelevance(query);
        return chunks.stream().sorted(Comparator.comparingInt((RetrievedChunk hit) -> rank.score(hit.content()))
                .reversed()).limit(limit).toList();
    }
}
