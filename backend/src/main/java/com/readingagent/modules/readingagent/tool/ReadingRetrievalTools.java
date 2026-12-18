package com.readingagent.modules.readingagent.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.rag.model.RetrievedChunk;
import com.readingagent.modules.rag.service.RagRetrievalService;
import com.readingagent.modules.readingagent.context.EvidenceRegistry;
import com.readingagent.modules.readingagent.context.ChapterPassages;
import com.readingagent.modules.readingagent.context.SpoilerBoundary;
import com.readingagent.modules.readingagent.context.EvidenceRegistry.RegisteredEvidence;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.retrieval.digest.ChapterDigestService;
import com.readingagent.modules.retrieval.digest.ChapterDigestVO;
import com.readingagent.modules.retrieval.model.PassageMatch;
import com.readingagent.modules.retrieval.service.LibraryPassageRetrievalService;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Native Spring AI 1.1 retrieval tools: passage search (hybrid + spoiler-safe first-mention),
 * chapter reading, and lazy L1 chapter outline navigation.
 */
@Component
public class ReadingRetrievalTools {
    private static final int CHAPTER_LONG_CONTEXT_CHARS = 6000;

    private final RagRetrievalService ragRetrieval;
    private final LibraryPassageRetrievalService libraryRetrieval;
    private final ChapterDigestService chapterDigestService;
    private final JdbcTemplate jdbc;

    public ReadingRetrievalTools(
            RagRetrievalService ragRetrieval,
            LibraryPassageRetrievalService libraryRetrieval,
            ChapterDigestService chapterDigestService,
            JdbcTemplate jdbc) {
        this.ragRetrieval = ragRetrieval;
        this.libraryRetrieval = libraryRetrieval;
        this.chapterDigestService = chapterDigestService;
        this.jdbc = jdbc;
    }

    @Tool(name = "search_passages",
            description = "Search book passages by keyword or concept. Use mode='FIRST_MENTION' to find "
                    + "where a character, place or term first appeared without spoilers; use mode='HYBRID' "
                    + "for general passage lookup.")
    public String searchPassages(
            @ToolParam(description = "Search query, character name, term or concept") String query,
            @ToolParam(required = false, description = "Optional book ID when searching in library scope") Long bookId,
            @ToolParam(required = false, description = "HYBRID (default) or FIRST_MENTION") String mode,
            @ToolParam(required = false, description = "Max results between 1 and 8") Integer limit,
            ToolContext toolContext) {
        ResolvedScope scope = AgentToolContextKeys.requireScope(toolContext);
        EvidenceRegistry registry = AgentToolContextKeys.requireRegistry(toolContext);
        String trimmed = query == null ? "" : query.trim();
        if (trimmed.isEmpty()) {
            return "Query is empty; provide a keyword, character name, or phrase.";
        }
        int boundedLimit = limit == null ? 5 : Math.max(1, Math.min(limit, 8));
        Long effectiveBookId = AgentToolContextKeys.enforceBookId(scope, bookId);
        boolean around = scope.isBookLocked() && scope.spoilerGuard() && "EVENT_WINDOW".equals(mode);
        boolean firstMention = around || "FIRST_MENTION".equalsIgnoreCase(mode == null ? "" : mode.strip());
        if (scope.hasNoVerifiedText()) return "No verified reading position. Ask for an excerpt.";

        return UserContext.callAs(scope.userId(), () -> {
            if (effectiveBookId != null) {
                String bookTitle = resolveBookTitle(scope, effectiveBookId);
                List<RetrievedChunk> chunks = scope.chapterOnly()
                        ? ChapterPassages.read(ragRetrieval, scope, trimmed, firstMention, boundedLimit)
                        : firstMention
                        ? ragRetrieval.findFirstMentions(effectiveBookId, trimmed, scope.maxChunkIndex(), 2, 2)
                        : ragRetrieval.retrieve(effectiveBookId, trimmed, boundedLimit, scope.maxChunkIndex(),
                                hit -> SpoilerBoundary.visiblePassage(scope, hit));
                if (around) {
                    // A change of subject often occurs in a neighbouring paragraph without the name.
                    // Expand only from a visible literal hit. Never use a match in an unread suffix.
                    var passages = new java.util.LinkedHashMap<Long, RetrievedChunk>();
                    var seeds = chunks.stream().map(hit -> SpoilerBoundary.visiblePassage(scope, hit))
                            .filter(java.util.Objects::nonNull).filter(hit -> hit.content().contains(trimmed))
                            .limit(2).toList();
                    for (var hit : seeds) {
                        var anchor = hit.anchor();
                        int start = Math.max(scope.chapterOnly() ? scope.chapterStart() : 0, anchor.chunkIndex() - 1);
                        int end = Math.min(scope.maxChunkIndex(), anchor.chunkIndex() + 3);
                        passages.putIfAbsent(hit.chunkId(), hit);
                        for (var nearby : ragRetrieval.chapterWindow(effectiveBookId, anchor.spineIndex(), start, end)) {
                            var visible = SpoilerBoundary.visiblePassage(scope, nearby);
                            if (visible != null && visible.anchor().spineIndex() == anchor.spineIndex()
                                    && visible.anchor().chunkIndex() >= start && visible.anchor().chunkIndex() <= end) {
                                passages.putIfAbsent(visible.chunkId(), visible);
                            }
                        }
                    }
                    chunks = passages.values().stream().limit(boundedLimit).toList();
                }
                if (chunks.isEmpty()) {
                    return "No passages matched '" + trimmed + "'. Try a shorter alias, alternate spelling, or related term.";
                }
                if (ragRetrieval.parentContextEnabled() && !firstMention && scope.spoilerGuard() && !scope.chapterOnly()) {
                    chunks = ragRetrieval.withParent(chunks,scope.maxChunkIndex(),hit -> SpoilerBoundary.visiblePassage(scope,hit));
                }
                List<String> cards = new ArrayList<>(chunks.size());
                for (RetrievedChunk hit : chunks) {
                    var chunk = firstMention ? SpoilerBoundary.visiblePassage(scope, hit) : hit;
                    if (chunk == null) continue;
                    RegisteredEvidence entry = registry.registerPassage(
                            chunk.chunkId(),
                            chunk.bookId(),
                            bookTitle,
                            chunk.anchor() == null ? null : chunk.anchor().chapterTitle(),
                            chunk.content(),
                            chunk.anchor() == null ? null : chunk.anchor().spineIndex(),
                            chunk.anchor() == null ? null : chunk.anchor().chunkIndex(),
                            null);
                    if (entry != null) {
                        cards.add(EvidenceRegistry.toCompactIndexCard(entry));
                    }
                }
                return formatCards("Passages found", cards);
            }

            List<PassageMatch> matches = libraryRetrieval.search(trimmed, null, boundedLimit);
            if (matches.isEmpty()) {
                return "No library passages matched '" + trimmed + "'. Try another keyword or search reader notes.";
            }
            List<String> cards = new ArrayList<>(matches.size());
            for (PassageMatch match : matches) {
                RegisteredEvidence entry = registry.registerPassage(
                        match.chunkId(),
                        match.bookId(),
                        match.bookTitle(),
                        match.anchor() == null ? null : match.anchor().chapterTitle(),
                        match.content(),
                        match.anchor() == null ? null : match.anchor().spineIndex(),
                        match.anchor() == null ? null : match.anchor().chunkIndex(),
                        null);
                if (entry != null) {
                    cards.add(EvidenceRegistry.toCompactIndexCard(entry));
                }
            }
            return formatCards("Library passages found", cards);
        });
    }

    @Tool(name = "read_chapter",
            description = "Read passages from a specific chapter (by spineIndex) of the active book for "
                    + "chapter review, comprehension quizzes, or deeper context. Respects spoiler guard.")
    public String readChapter(
            @ToolParam(required = false, description = "Optional book ID (locked to active book when reading)") Long bookId,
            @ToolParam(description = "1-based chapter spine index to read") Integer spineIndex,
            ToolContext toolContext) {
        ResolvedScope scope = AgentToolContextKeys.requireScope(toolContext);
        EvidenceRegistry registry = AgentToolContextKeys.requireRegistry(toolContext);
        Long effectiveBookId = AgentToolContextKeys.enforceBookId(scope, bookId);
        if (effectiveBookId == null) {
            return "Cannot read chapter without a target bookId.";
        }
        int targetSpine = spineIndex != null ? spineIndex : (scope.spineIndex() != null ? scope.spineIndex() : 1);
        if (targetSpine < 1) {
            return "spineIndex must be >= 1.";
        }
        if (scope.hasNoVerifiedText()) return "No verified reading position. Ask for an excerpt.";
        if (scope.chapterOnly() && targetSpine != scope.spineIndex()) return "Only the current chapter is available.";
        if (scope.spoilerGuard() && targetSpine > scope.spineIndex()) {
            return "Blocked by spoiler guard: chapter spine " + targetSpine
                    + " is ahead of current reading progress (spine " + scope.spineIndex() + ").";
        }

        return UserContext.callAs(scope.userId(), () -> {
            String bookTitle = resolveBookTitle(scope, effectiveBookId);
            List<RetrievedChunk> chunks = scope.chapterOnly()
                    ? ChapterPassages.read(ragRetrieval, scope, null, false, 8)
                    : ragRetrieval.retrieveChapterForLongContext(
                    effectiveBookId, targetSpine, scope.maxChunkIndex(), CHAPTER_LONG_CONTEXT_CHARS);
            if (chunks.isEmpty()) {
                return "Chapter spine " + targetSpine + " has no readable indexed passages within current scope.";
            }
            List<String> cards = new ArrayList<>(chunks.size());
            for (RetrievedChunk hit : chunks) {
                var chunk = SpoilerBoundary.visiblePassage(scope, hit);
                if (chunk == null) continue;
                RegisteredEvidence entry = registry.registerPassage(
                        chunk.chunkId(),
                        chunk.bookId(),
                        bookTitle,
                        chunk.anchor() == null ? null : chunk.anchor().chapterTitle(),
                        chunk.content(),
                        chunk.anchor() == null ? null : chunk.anchor().spineIndex(),
                        chunk.anchor() == null ? null : chunk.anchor().chunkIndex(),
                        null);
                if (entry != null) {
                    cards.add(EvidenceRegistry.toCompactIndexCard(entry));
                }
            }
            return formatCards("Chapter spine " + targetSpine + " loaded (" + cards.size() + " passages)", cards);
        });
    }

    @Tool(name = "get_book_outline",
            description = "Get spoiler-safe L1 chapter digests and key entities up to the reader's current "
                    + "chapter (or the full book in WHOLE_BOOK scope) for catch-up recaps, character tracking, "
                    + "and structural navigation.")
    public String getBookOutline(
            @ToolParam(required = false, description = "Optional book ID (locked to active book when reading)") Long bookId,
            ToolContext toolContext) {
        ResolvedScope scope = AgentToolContextKeys.requireScope(toolContext);
        EvidenceRegistry registry = AgentToolContextKeys.requireRegistry(toolContext);
        Long effectiveBookId = AgentToolContextKeys.enforceBookId(scope, bookId);
        if (effectiveBookId == null) {
            return "Cannot fetch book outline without a target bookId.";
        }
        if (scope.chapterOnly() || scope.hasNoVerifiedText() || (scope.spoilerGuard() && scope.effectiveMaxSpine() == 0)) {
            return "No completed chapters within the reading boundary.";
        }

        return UserContext.callAs(scope.userId(), () -> {
            try {
                List<ChapterDigestVO> digests = chapterDigestService.onlineOutline(
                        scope.userId(), effectiveBookId, scope.effectiveMaxSpine(), scope.spoilerGuard());
                if (digests.isEmpty()) {
                    return "No indexed chapters available for this book yet.";
                }
                for (ChapterDigestVO digest : digests) {
                    registry.addDigest(digest);
                }
                String overview = digests.stream()
                        .limit(12)
                        .map(d -> "spine " + d.spineIndex()
                                + " [" + d.sectionRole().displayLabel() + "] "
                                + (d.chapterTitle() == null ? "" : d.chapterTitle()))
                        .collect(Collectors.joining("; "));
                return "Loaded " + digests.size() + " chapter digests: " + overview;
            } catch (BusinessException exception) {
                return "Outline temporarily unavailable.";
            }
        });
    }

    private String resolveBookTitle(ResolvedScope scope, Long bookId) {
        if (bookId != null && bookId.equals(scope.bookId()) && scope.bookTitle() != null) {
            return scope.bookTitle();
        }
        List<String> titles = jdbc.queryForList(
                "SELECT title FROM books WHERE id = ? AND user_id = ?", String.class, bookId, scope.userId());
        return titles.isEmpty() ? "" : titles.getFirst();
    }

    private static String formatCards(String header, List<String> cards) {
        String joined = cards.stream().limit(8).collect(Collectors.joining("\n"));
        return header + ":\n" + joined;
    }

    static String normalizeMode(String mode) {
        return mode == null ? "HYBRID" : mode.trim().toUpperCase(Locale.ROOT);
    }
}
