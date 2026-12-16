package com.readingagent.modules.readingagent.engine;

import com.readingagent.modules.readingagent.context.EvidenceRegistry;
import com.readingagent.modules.readingagent.context.SpoilerBoundary;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;

/** Locate the selected words inside already visible text, without advancing the page boundary. */
final class SelectionEvidence {
    record Slice(long id, String title, int index, String text) {}

    static void register(JdbcTemplate jdbc, ResolvedScope scope, EvidenceRegistry registry) {
        if (scope.hasNoVerifiedText() || scope.visibleChars() == null || scope.selection() == null) return;
        var selection = scope.selection();
        if (selection.quote() == null || selection.quote().isBlank()) return;
        var spine = SpoilerBoundary.spineIndexFromCfi(selection.cfi());
        if (spine != null && !spine.equals(scope.spineIndex())) return;
        var rows = jdbc.query("""
                SELECT c.id, c.chapter_title, c.chunk_index, c.content FROM book_chunks c
                JOIN parse_jobs j ON j.user_id=c.user_id AND j.book_id=c.book_id
                WHERE c.user_id=? AND c.book_id=? AND c.chunk_index BETWEEN ? AND ? AND c.section_role='BODY'
                  AND c.anchor_json ->> 'spineIndex'=CAST(? AS text)
                  AND j.status='READY' AND c.embedding_model=j.embedding_model
                ORDER BY c.chunk_index DESC
                """, (rs, i) -> {
            String text = rs.getString("content");
            int index = rs.getInt("chunk_index");
            if (index == scope.maxChunkIndex()) text = text.substring(0, Math.min(text.length(), scope.visibleChars()));
            return new Slice(rs.getLong("id"), rs.getString("chapter_title"), index, text);
        }, scope.userId(), scope.bookId(), Math.max(0, scope.maxChunkIndex()-5), scope.maxChunkIndex(), scope.spineIndex());
        for (var row : locate(rows, selection.quote(), selection.beforeContext())) {
            registry.registerPassage(row.id(), scope.bookId(), scope.bookTitle(), row.title(), row.text(),
                    scope.spineIndex(), row.index(), "BODY");
        }
    }

    static List<Slice> locate(List<Slice> newestFirst, String quote, String before) {
        String target = compact(quote);
        if (target.isBlank()) return List.of();
        String context = before == null ? "" : compact(before);
        String prefix = context.substring(Math.max(0, context.length()-32));
        List<Slice> fallback = List.of();
        for (int i = 0; i < newestFirst.size(); i++) {
            var last = newestFirst.get(i);
            String window = compact(last.text());
            for (int j = i; j < newestFirst.size(); j++) {
                var row = newestFirst.get(j);
                if (last.index()-row.index() != j-i || !Objects.equals(last.title(), row.title())) break;
                String text = compact(row.text());
                if (j > i) {
                    int overlap = Math.min(text.length(), window.length());
                    while (overlap > 0 && !text.regionMatches(text.length()-overlap, window, 0, overlap)) overlap--;
                    window = text + window.substring(overlap);
                }
                if (window.contains(target) && (j == i || !text.contains(target))) {
                    var hit = newestFirst.subList(i, j+1);
                    if (window.contains(prefix + target)) return hit;
                    if (fallback.isEmpty()) fallback = hit;
                    break;
                }
                if (window.length() > target.length()+text.length()) break;
            }
        }
        return fallback;
    }

    private static String compact(String text) {
        return text.replaceAll("[\\s\\p{Z}]+", "");
    }
}
