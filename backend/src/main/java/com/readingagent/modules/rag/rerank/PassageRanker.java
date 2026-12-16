package com.readingagent.modules.rag.rerank;

import com.readingagent.modules.rag.model.RetrievedChunk;
import com.readingagent.modules.retrieval.service.PgroongaQuerySanitizer;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Reorder direct RRF hits, never their adjacent chunks. Only receives scope-clipped text. */
public final class PassageRanker {
    private static final Pattern FILLER = Pattern.compile(
            "请问|告诉我|能否|什么|怎么|如何|为什么|哪些|哪个|多少|这里|本书|文中|时候|原文|书中|这段|请用|里面|有何");
    private PassageRanker() {}

    public static List<RetrievedChunk> merge(List<RetrievedChunk> full, List<List<RetrievedChunk>> groups, int limit) {
        var result = new java.util.LinkedHashMap<Long,RetrievedChunk>();
        for (var group : groups) {
            if (!group.isEmpty()) result.putIfAbsent(group.getFirst().chunkId(), group.getFirst());
        }
        for (var hit : full) result.putIfAbsent(hit.chunkId(), hit);
        for (var group : groups) for (var hit : group) result.putIfAbsent(hit.chunkId(), hit);
        return result.values().stream().limit(limit).toList();
    }

    // Score short overlapping children but always return the already clipped parent, once.
    public static List<RetrievedChunk> rankWindows(String query, List<RetrievedChunk> parents, int limit,
                                           ChunkReranker reranker) {
        var byId = new java.util.LinkedHashMap<Long,RetrievedChunk>();
        var children = new java.util.ArrayList<RetrievedChunk>();
        for (var parent : parents) {
            byId.put(parent.chunkId(), parent);
            String text = parent.content();
            for (int offset = 0; offset < text.length() && offset < 1536; offset += 256) {
                int start = offset > 0 && Character.isLowSurrogate(text.charAt(offset)) ? offset-1 : offset;
                int end = Math.min(text.length(), start+320);
                if (Character.isHighSurrogate(text.charAt(end-1))) end--;
                children.add(new RetrievedChunk(parent.chunkId(), parent.bookId(), text.substring(start,end),
                        parent.anchor(), parent.sectionRole()));
                if (end == text.length()) break;
            }
        }
        return reranker.rerank(query, order(query, children), children.size()).stream()
                .map(child -> byId.get(child.chunkId())).distinct().limit(limit).toList();
    }

    public static List<RetrievedChunk> order(String query, List<RetrievedChunk> candidates) {
        if (candidates.size() < 2) return candidates;
        String contentQuery = FILLER.matcher(query.toLowerCase(Locale.ROOT)).replaceAll(" ");
        var terms = Arrays.stream(PgroongaQuerySanitizer.expandedPassageQuery(contentQuery).split(" OR "))
                .filter(t -> t.length() >= 2).distinct().toList();
        if (terms.isEmpty()) return candidates;
        var texts = candidates.stream().map(c -> c.content().toLowerCase(Locale.ROOT)).toList();
        double[] scores = new double[candidates.size()];
        for (int i = 0; i < scores.length; i++) scores[i] = 2.0 / (1 + i * 0.25);
        for (String term : terms) {
            long frequency = texts.stream().filter(t -> t.contains(term)).count();
            if (frequency == 0) continue;
            double weight = Math.log((1.0 + texts.size()) / (1.0 + frequency)) * Math.min(2.0, term.length()/2.0);
            for (int i = 0; i < scores.length; i++) {
                if (texts.get(i).contains(term)) scores[i] += weight;
            }
        }
        // The original ranking breaks ties; repeated terms within a passage count once.
        return java.util.stream.IntStream.range(0, scores.length).boxed()
                .sorted(Comparator.<Integer>comparingDouble(i -> scores[i]).reversed())
                .map(candidates::get).toList();
    }
}
