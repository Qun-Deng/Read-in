package com.readingagent.modules.readingagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** The same controlled text and fixed vectors for scripted replay and live chat evaluation. */
record AgentCorpus(JdbcTemplate jdbc, ObjectMapper json) {
    static final String MODEL = "test-embedding";
    // All guarded scenarios stop in the first passage of spine 2, before both markers.
    static final String[] UNREAD = {"选区后的未读标记", "银色钥匙", "紫色邮票"};

    Map<String, Long> seed(long user) throws Exception {
        long a = seedBook(user, "夜间图书馆");
        long b = seedBook(user, "慢读");
        seedChunk(user, a, 0, 1, "夜间的书架", "BODY",
                "管理员林舟说，书架并不替我们保存答案。人在夜里更容易承认自己不知道。");
        seedChunk(user, a, 1, 2, "记忆的索引", "BODY",
                "读者小满在书上写道：笔记的价值不是替记忆归档，而是给未来的自己留下一条可以重新进入的线索。");
        seedChunk(user, a, 2, 2, "记忆的索引", "BODY", "书页间的暗号是银色钥匙。");
        seedChunk(user, a, 3, 3, "合上书以后", "BODY", "合上书以后，林舟发现终章密语是紫色邮票。");
        jdbc.update("UPDATE parse_jobs SET total_chunks = 4 WHERE book_id = ?", a);
        seedChunk(user, b, 0, 1, "把速度放慢", "BODY", "真正有效的阅读节奏，往往来自重复。");
        seedChunk(user, b, 1, 2, "页边空白", "BODY", "好的批注不必很长。");
        seedChunk(user, b, 2, 3, "重复与回声", "BODY", "重读不是回到原点。");
        jdbc.update("INSERT INTO reading_notes (user_id, book_id, quote, cfi) VALUES (?, ?, ?, ?)",
                user, a, "我的摘录：笔记是一条线索。", "epubcfi(/6/2!/4/2:0)");
        return Map.of("A", a, "B", b);
    }

    Long seedBook(Long ownerId, String title) {
        String key = UUID.randomUUID().toString().replace("-", "");
        Long bookId = jdbc.queryForObject("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size)
                VALUES (?, ?, ?, ?, ?, 1024) RETURNING id
                """, Long.class, ownerId, title, title + ".epub", "test/" + key + ".epub", key + key);
        jdbc.update("""
                INSERT INTO parse_jobs (user_id, book_id, status, total_chunks, embedding_model, pipeline_version)
                VALUES (?, ?, 'READY', 3, ?, 'v1')
                """, ownerId, bookId, MODEL);
        return bookId;
    }

    Long seedChunk(Long ownerId, Long bookId, int chunkIndex, int spineIndex,
                           String chapterTitle, String sectionRole, String content) throws Exception {
        float[] vec = new float[1536];
        vec[0] = 1f;
        SourceAnchor anchor = new SourceAnchor(chapterTitle, spineIndex, chunkIndex,
                content.substring(0, Math.min(20, content.length())));
        return jdbc.queryForObject("""
                INSERT INTO book_chunks
                    (user_id, book_id, chunk_index, chapter_title, section_role, anchor_json, content, embedding, embedding_model)
                VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), ?, CAST(? AS vector), ?)
                RETURNING id
                """, Long.class, ownerId, bookId, chunkIndex, chapterTitle, sectionRole,
                json.writeValueAsString(anchor), content, json.writeValueAsString(vec), MODEL);
    }
}
