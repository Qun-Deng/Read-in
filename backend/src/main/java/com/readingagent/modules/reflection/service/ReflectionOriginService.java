package com.readingagent.modules.reflection.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.reflection.mapper.ReflectionMapper;
import com.readingagent.modules.reflection.model.dto.CreateReflectionRequest;
import com.readingagent.modules.reflection.model.vo.ReflectionVO;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReflectionOriginService {
    private final JdbcTemplate jdbc;
    private final ReflectionService reflections;
    private final ReflectionMapper mapper;

    public ReflectionOriginService(JdbcTemplate jdbc, ReflectionService reflections, ReflectionMapper mapper) {
        this.jdbc = jdbc;
        this.reflections = reflections;
        this.mapper = mapper;
    }

    @Transactional
    public ReflectionVO save(long bookId, UUID requestId, UUID saveId, String content) {
        long owner = UserContext.getUserId();
        var answers = jdbc.queryForList("""
                SELECT a.id FROM chat_messages a
                JOIN chat_sessions s ON s.id=a.session_id AND s.user_id=a.user_id
                JOIN chat_messages q ON q.session_id=a.session_id AND q.user_id=a.user_id AND q.request_id=a.request_id
                WHERE a.user_id=? AND a.request_id=? AND a.role='ASSISTANT' AND a.status='COMPLETED'
                  AND s.scope='BOOK' AND s.book_id=? AND q.role='USER' AND q.status='COMPLETED'
                  AND q.scope_level IS NOT NULL AND q.scope_level <> 'LIBRARY' AND q.reading_link IS NULL
                FOR UPDATE OF a
                """, Long.class, owner, requestId, bookId);
        if (answers.isEmpty()) throw unavailable();
        var saved = jdbc.queryForList("""
                SELECT reflection_id FROM reflection_origins WHERE user_id=? AND save_id=? AND request_id=?
                """, Long.class, owner, saveId, requestId);
        if (!saved.isEmpty()) return mapper.findOwned(owner, saved.getFirst());
        var reflection = reflections.create(bookId, new CreateReflectionRequest(null, null, content));
        attach(reflection, answers.getFirst(), requestId, saveId, false);
        return reflection;
    }

    // Proposals already hold the answer lock and (for linked reading) the session lock.
    public void attach(ReflectionVO reflection, long answerId, UUID requestId, UUID saveId, boolean linked) {
        long owner = UserContext.getUserId();
        var ids = jdbc.queryForList("""
                SELECT c.id FROM chat_message_citations c
                JOIN chat_messages a ON a.id=c.message_id AND a.user_id=c.user_id
                JOIN chat_messages q ON q.user_id=a.user_id AND q.session_id=a.session_id AND q.request_id=a.request_id
                LEFT JOIN book_chunks k ON k.id=c.chunk_id AND k.user_id=c.user_id
                LEFT JOIN reading_notes n ON n.id=c.note_id AND n.user_id=c.user_id
                LEFT JOIN reading_reflections r ON r.id=c.reflection_id AND r.user_id=c.user_id
                LEFT JOIN book_chunks boundary ON boundary.user_id=q.user_id AND boundary.book_id=?
                    AND boundary.chunk_index=q.max_chunk_index AND boundary.created_at<=q.created_at
                WHERE a.id=? AND a.user_id=? AND a.request_id=? AND q.role='USER'
                  AND (coalesce(k.book_id,n.book_id,r.book_id)=?
                    OR (? AND coalesce(k.book_id,n.book_id)=(q.reading_link->>'targetBookId')::bigint))
                  AND (q.spoiler_guard IS NOT TRUE OR (boundary.id IS NOT NULL AND (
                    (k.section_role='BODY' AND k.chunk_index <= q.max_chunk_index AND k.created_at <= q.created_at
                        AND (k.chunk_index < q.max_chunk_index OR q.agent_visible_chars IS NULL
                             OR (q.agent_visible_chars > 0 AND char_length(c.agent_excerpt) <= q.agent_visible_chars)))
                    OR r.spine_index < (boundary.anchor_json->>'spineIndex')::int
                    OR (n.id IS NOT NULL AND c.agent_excerpt IS NOT NULL AND
                        ceil(substring(lower(n.cfi) from '^epubcfi[(][[:space:]]*/6/([0-9]{1,9})')::numeric / 2)
                            < (boundary.anchor_json->>'spineIndex')::int))))
                FOR SHARE OF c
                """, Long.class, reflection.bookId(), answerId, owner, requestId, reflection.bookId(), linked);
        if (ids.isEmpty()) {
            if (saveId != null || linked) throw unavailable();
            return; // Historical cards without evidence remain valid hand-written drafts.
        }
        if (linked && jdbc.queryForObject("""
                SELECT count(DISTINCT k.book_id) FROM chat_message_citations c
                JOIN book_chunks k ON k.id=c.chunk_id AND k.user_id=c.user_id
                JOIN chat_messages q ON q.user_id=c.user_id AND q.request_id=? AND q.role='USER'
                WHERE c.message_id=? AND c.user_id=? AND k.book_id IN (?, (q.reading_link->>'targetBookId')::bigint)
                  AND (q.reading_link->>'sourceBookId')::bigint=?
                """, Integer.class, requestId, answerId, owner, reflection.bookId(), reflection.bookId()) != 2) {
            throw unavailable();
        }
        int inserted = jdbc.update("""
                INSERT INTO reflection_origins(reflection_id,user_id,request_id,save_id)
                VALUES (?,?,?,?) ON CONFLICT DO NOTHING
                """, reflection.id(), owner, requestId, saveId);
        if (inserted == 0) throw new BusinessException(409, "保存标识已用于另一篇札记");
        jdbc.batchUpdate("INSERT INTO reflection_sources(reflection_id,citation_id) VALUES (?,?)",
                ids, ids.size(), (ps, id) -> {
                    ps.setLong(1, reflection.id());
                    ps.setLong(2, id);
                });
    }

    public record Source(String label, String type, Long refId, Long bookId, String bookTitle,
                         String chapterTitle, String cfi, Integer spineIndex, String excerpt) {}

    public ReflectionVO find(long id) {
        var result = mapper.findOwned(UserContext.getUserId(), id);
        if (result == null) throw new BusinessException(404, "札记不存在");
        return result;
    }

    public List<Source> sources(long id) {
        long owner = UserContext.getUserId();
        find(id);
        // Never expand a clipped excerpt with current text, even if the book is now fully read.
        return jdbc.query("""
                SELECT c.citation_label, b.id, b.title,
                       CASE WHEN k.id IS NOT NULL THEN 'PASSAGE' WHEN n.id IS NOT NULL THEN 'NOTE'
                            WHEN r.id IS NOT NULL THEN 'REFLECTION' END AS kind,
                       coalesce(k.id,n.id,r.id) AS ref,
                       coalesce(n.chapter_title,r.chapter_title,k.anchor_json->>'chapterTitle',k.chapter_title) AS chapter,
                       n.cfi, coalesce(r.spine_index,(k.anchor_json->>'spineIndex')::int) AS spine,
                       CASE WHEN n.updated_at > c.created_at THEN NULL ELSE c.agent_excerpt END AS excerpt
                FROM reflection_origins o JOIN reflection_sources x USING(reflection_id)
                LEFT JOIN chat_messages a ON a.user_id=o.user_id AND a.request_id=o.request_id
                      AND a.role='ASSISTANT' AND a.status='COMPLETED'
                LEFT JOIN chat_message_citations c ON c.id=x.citation_id AND c.message_id=a.id AND c.user_id=o.user_id
                LEFT JOIN book_chunks k ON k.id=c.chunk_id AND k.user_id=o.user_id
                LEFT JOIN reading_notes n ON n.id=c.note_id AND n.user_id=o.user_id
                LEFT JOIN reading_reflections r ON r.id=c.reflection_id AND r.user_id=o.user_id
                LEFT JOIN books b ON b.id=coalesce(k.book_id,n.book_id,r.book_id) AND b.user_id=o.user_id
                WHERE o.reflection_id=? AND o.user_id=? ORDER BY x.citation_id
                """, (rs, i) -> new Source(rs.getString("citation_label"), rs.getString("kind"),
                rs.getObject("ref", Long.class), rs.getObject("id", Long.class), rs.getString("title"),
                rs.getString("chapter"), rs.getString("cfi"), rs.getObject("spine", Integer.class),
                rs.getString("excerpt")), id, owner);
    }

    private static BusinessException unavailable() {
        return new BusinessException(409, "原回答或依据已失效，无法保存");
    }
}
