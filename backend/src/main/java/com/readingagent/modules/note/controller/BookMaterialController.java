package com.readingagent.modules.note.controller;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.result.PageResult;
import com.readingagent.common.result.Result;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.note.model.NoteColor;
import com.readingagent.modules.note.model.vo.NoteVO;
import com.readingagent.modules.reflection.model.vo.ReflectionVO;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/books/{bookId}/materials")
public class BookMaterialController {
    enum Kind { ALL, NOTE, ANNOTATION, REFLECTION }
    record Entry(NoteVO note, ReflectionVO reflection, boolean favorite) {}
    record Matches(PageResult<Entry> results, List<String> chapters, boolean emptyBook) {}

    private final JdbcClient jdbc;

    public BookMaterialController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private static final String MATERIALS = """
            WITH materials AS (
                SELECT id, 'NOTE' AS kind, cfi, quote, content, color, NULL::int AS spine_index,
                       chapter_title, favorite, created_at, updated_at
                FROM reading_notes WHERE book_id = :book AND user_id = :owner
                UNION ALL
                SELECT id, 'REFLECTION', NULL, NULL, content, NULL, spine_index,
                       chapter_title, favorite, created_at, updated_at
                FROM reading_reflections WHERE book_id = :book AND user_id = :owner
            )
            """;
    private static final String FILTER = """
            FROM materials
            WHERE (:kind = 'ALL' OR :kind = kind
                   OR (:kind = 'ANNOTATION' AND kind = 'NOTE' AND btrim(content) <> ''))
              AND (:color = '' OR kind = 'REFLECTION' OR color = :color)
              AND (:chapter = '' OR chapter_title = :chapter)
              AND (NOT :favorites OR favorite)
              AND (:q = '' OR strpos(lower(quote), lower(:q)) > 0 OR strpos(lower(content), lower(:q)) > 0)
            """;

    @GetMapping
    public Result<Matches> search(@PathVariable long bookId,
            @RequestParam(defaultValue = "ALL") Kind kind,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "") String chapter,
            @RequestParam(defaultValue = "") String color,
            @RequestParam(defaultValue = "false") boolean favorites,
            @RequestParam(defaultValue = "1") int page) {
        if (page < 1 || q.length() > 255 || chapter.length() > 255) throw new BusinessException("筛选条件无效");
        Long owner = UserContext.getUserId();
        String title = jdbc.sql("SELECT title FROM books WHERE id = ? AND user_id = ?")
                .params(bookId, owner).query(String.class).optional()
                .orElseThrow(() -> new BusinessException(404, "书籍不存在"));
        var chapters = jdbc.sql(MATERIALS + "SELECT DISTINCT coalesce(chapter_title, '') FROM materials ORDER BY 1")
                .param("book", bookId).param("owner", owner).query(String.class).list();
        var filters = java.util.Map.of("book", bookId, "owner", owner, "kind", kind.name(), "color", color,
                "chapter", chapter, "favorites", favorites, "q", q.strip());
        int size = 20;
        long total = jdbc.sql(MATERIALS + "SELECT count(*) " + FILTER).params(filters).query(Long.class).single();
        var records = jdbc.sql(MATERIALS + "SELECT * " + FILTER
                        + " ORDER BY created_at DESC, kind, id DESC LIMIT :size OFFSET :offset")
                .params(filters).param("size", size).param("offset", (long) (page - 1) * size)
                .query((rs, row) -> {
                    long id = rs.getLong("id");
                    var created = rs.getObject("created_at", OffsetDateTime.class);
                    var updated = rs.getObject("updated_at", OffsetDateTime.class);
                    String chapterTitle = rs.getString("chapter_title");
                    String content = rs.getString("content");
                    boolean favorite = rs.getBoolean("favorite");
                    if ("NOTE".equals(rs.getString("kind"))) {
                        return new Entry(new NoteVO(id, bookId, rs.getString("cfi"), rs.getString("quote"),
                                chapterTitle, content, NoteColor.valueOf(rs.getString("color")), created, updated),
                                null, favorite);
                    }
                    return new Entry(null, new ReflectionVO(id, bookId, title, rs.getObject("spine_index", Integer.class),
                            chapterTitle, content, created, updated), favorite);
                }).list();
        return Result.success(new Matches(new PageResult<>(records, page, size, total, (total + size - 1) / size),
                chapters.stream().filter(c -> !c.isBlank()).toList(), chapters.isEmpty()));
    }

    @PutMapping("/{kind}/{id}/favorite")
    public Result<Void> favorite(@PathVariable long bookId, @PathVariable Kind kind,
            @PathVariable long id, @RequestParam boolean value) {
        String table = switch (kind) {
            case NOTE -> "reading_notes";
            case REFLECTION -> "reading_reflections";
            default -> throw new BusinessException("资料类型无效");
        };
        if (jdbc.sql("UPDATE " + table + " SET favorite = ? WHERE id = ? AND user_id = ? AND book_id = ?")
                .params(value, id, UserContext.getUserId(), bookId).update() == 0) {
            throw new BusinessException(404, "资料不存在");
        }
        return Result.success();
    }
}
