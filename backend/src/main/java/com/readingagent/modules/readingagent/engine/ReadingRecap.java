package com.readingagent.modules.readingagent.engine;

import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.note.model.NoteColor;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.model.RetrievedChunk;
import com.readingagent.modules.readingagent.context.SpoilerBoundary;
import com.readingagent.modules.readingagent.tool.ReaderKnowledgeTools;
import java.util.Comparator;
import org.springframework.jdbc.core.JdbcTemplate;

/** Read backwards from the verified page start. Do not use whole-chapter summaries or session memory. */
record ReadingRecap(JdbcTemplate jdbc) {
    void gather(RunState run, boolean allowNotes) {
        var scope = run.scope;
        if (scope.hasNoVerifiedText() || run.budget.reserveTools(1) == 0) return;
        long start = System.nanoTime();
        run.toolCalls++;
        var recent = jdbc.query("""
                SELECT c.id, c.chunk_index, c.chapter_title, c.content,
                       (c.anchor_json ->> 'spineIndex')::int AS spine
                FROM book_chunks c JOIN parse_jobs j ON j.user_id=c.user_id AND j.book_id=c.book_id
                WHERE c.user_id=? AND c.book_id=? AND j.status='READY' AND j.embedding_model=c.embedding_model
                  AND c.section_role='BODY' AND c.chunk_index <= ?
                ORDER BY c.chunk_index DESC LIMIT 4
                """, (rs, i) -> new RetrievedChunk(rs.getLong("id"), scope.bookId(), rs.getString("content"),
                new SourceAnchor(rs.getString("chapter_title"), rs.getInt("spine"), rs.getInt("chunk_index"), ""),
                "BODY"), scope.userId(), scope.bookId(), scope.maxChunkIndex());
        for (var raw : recent.reversed()) {
            var hit = SpoilerBoundary.visiblePassage(scope, raw);
            if (hit == null || hit.anchor().spineIndex() < 1 || hit.content().isBlank()) continue;
            var anchor = hit.anchor();
            run.registry.registerPassage(hit.chunkId(), hit.bookId(), scope.bookTitle(), anchor.chapterTitle(),
                    hit.content(), anchor.spineIndex(), anchor.chunkIndex(), hit.sectionRole());
        }
        run.step("tool:search_passages", "回看断点前的正文", (System.nanoTime() - start) / 1_000_000);
        if (!allowNotes || scope.hasNoBookNotes() || scope.spineIndex() <= 1
                || run.registry.evidenceCount() == 0 || run.budget.reserveTools(1) == 0) return;

        start = System.nanoTime();
        run.toolCalls++;
        // A free-form comment can describe later events even when attached to an early highlight.
        // Include just an exact quote, located in an earlier body section of this edition.
        var notes = jdbc.query("""
                SELECT n.id, n.cfi, n.quote, n.color, hit.chapter_title, hit.spine
                FROM reading_notes n
                JOIN LATERAL (
                    SELECT c.chapter_title, (c.anchor_json ->> 'spineIndex')::int AS spine
                    FROM book_chunks c JOIN parse_jobs j ON j.user_id=c.user_id AND j.book_id=c.book_id
                    WHERE c.user_id=n.user_id AND c.book_id=n.book_id AND c.section_role='BODY'
                      AND j.status='READY' AND c.embedding_model=j.embedding_model AND c.chunk_index <= ?
                      AND (c.anchor_json ->> 'spineIndex')::int < ?
                      AND strpos(c.content,n.quote)>0
                    ORDER BY c.chunk_index DESC LIMIT 1
                ) hit ON true
                WHERE n.user_id=? AND n.book_id=? AND length(trim(n.quote)) BETWEEN 2 AND 150
                ORDER BY n.created_at DESC, n.id DESC LIMIT 12
                """, (rs, i) -> new EvidenceItem(null, EvidenceItem.EvidenceType.NOTE, rs.getLong("id"), null, null,
                scope.bookId(), scope.bookTitle(), rs.getString("chapter_title"), rs.getString("quote"),
                rs.getString("cfi"), rs.getInt("spine"), NoteColor.valueOf(rs.getString("color"))), scope.maxChunkIndex(), scope.spineIndex(),
                scope.userId(), scope.bookId());
        notes.stream().filter(n -> n.spineIndex().equals(SpoilerBoundary.spineIndexFromCfi(n.cfi())))
                .filter(n -> SpoilerBoundary.allows(scope, n))
                .sorted(Comparator.comparing(EvidenceItem::spineIndex).reversed())
                .limit(2).forEach(run.registry::registerItem);
        run.step("tool:" + ReaderKnowledgeTools.SEARCH_NOTES, "核对此前的划线", (System.nanoTime() - start) / 1_000_000);
    }
}
