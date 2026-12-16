package com.readingagent.modules.readingagent.context;

import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.model.RetrievedChunk;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Server-side spoiler boundary for reader-owned evidence.
 *
 * <p>The reading scope carries a verified {@code spineIndex} and a per-book lock. Personal evidence
 * (notes, reflections, graph material, citations) must never cross that boundary just because it was
 * fetched through a library-wide tool. Items without a verifiable position are rejected while the
 * guard is active.
 */
public final class SpoilerBoundary {
    private static final Pattern CFI_SPINE = Pattern.compile("epubcfi\\(\\s*/6/(\\d+)", Pattern.CASE_INSENSITIVE);

    private SpoilerBoundary() {
    }

    public static boolean allows(ResolvedScope scope, EvidenceItem item) {
        if (scope == null || item == null) {
            return true;
        }
        if (!scope.spoilerGuard()) {
            return true;
        }
        if (scope.spineIndex() == null) return false;
        if (scope.isBookLocked() && !Objects.equals(scope.bookId(), item.bookId())) {
            return false;
        }
        Integer spine = item.spineIndex() != null ? item.spineIndex() : spineIndexFromCfi(item.cfi());
        if (spine == null) {
            // A note without a resolvable CFI cannot be proven to lie before the reader's progress.
            return false;
        }
        // Personal records have a chapter but no verified position relative to the page.
        return (!scope.chapterOnly() && spine < scope.spineIndex())
                || (spine.equals(scope.spineIndex()) && item.type() == EvidenceType.PASSAGE);
    }

    /** Clip before an index card, quote, or reranker can see any part of the unread suffix. */
    public static RetrievedChunk visiblePassage(ResolvedScope scope, RetrievedChunk hit) {
        if (!scope.spoilerGuard()) return hit;
        var anchor = hit.anchor();
        if (scope.hasNoVerifiedText() || !Objects.equals(scope.bookId(), hit.bookId())
                || anchor == null || anchor.spineIndex() > scope.spineIndex()
                || !scope.insideChapter(anchor.spineIndex(), anchor.chunkIndex())
                || anchor.chunkIndex() > scope.maxChunkIndex() || !"BODY".equals(hit.sectionRole())) return null;
        if (anchor.chunkIndex() != scope.maxChunkIndex() || scope.visibleChars() == null) return hit;
        String text = hit.content().substring(0, Math.min(hit.content().length(), scope.visibleChars()));
        var clipped = new SourceAnchor(anchor.chapterTitle(), anchor.spineIndex(), anchor.chunkIndex(),
                text.substring(0, Math.min(text.length(), 80)));
        return new RetrievedChunk(hit.chunkId(), hit.bookId(), text, clipped, hit.sectionRole());
    }

    /**
     * Reads the 1-based reading-order index from a standard EPUB CFI spine step, e.g.
     * {@code epubcfi(/6/8[ch04]!/4/2/1:0)} -> 4.
     */
    public static Integer spineIndexFromCfi(String cfi) {
        if (cfi == null || cfi.isBlank()) {
            return null;
        }
        Matcher matcher = CFI_SPINE.matcher(cfi.trim());
        if (!matcher.find()) {
            return null;
        }
        try {
            int step = Integer.parseInt(matcher.group(1));
            return Math.max(1, (step + 1) / 2);
        } catch (NumberFormatException exception) {
            return null;
        }
    }
}
