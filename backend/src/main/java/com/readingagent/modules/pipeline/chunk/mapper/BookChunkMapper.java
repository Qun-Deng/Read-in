package com.readingagent.modules.pipeline.chunk.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.readingagent.modules.agent.tool.CrossBookChunkRow;
import com.readingagent.modules.pipeline.chunk.entity.BookChunk;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface BookChunkMapper extends BaseMapper<BookChunk> {

    @Select("""
            <script>
            SELECT COALESCE(bool_and(embedding_model = 'lexical-only'), false)
            FROM parse_jobs
            WHERE user_id = #{userId} AND status = 'READY'
              <if test="excludeBookId != null">AND book_id != #{excludeBookId}</if>
            </script>
            """)
    boolean onlyLexicalBooks(@Param("userId") long userId, @Param("excludeBookId") Long excludeBookId);

    // Sample across the chapter, keeping its opening and the last permitted passage.
    @Select("""
            <script>
            WITH chapter AS (
                SELECT c.id, c.chunk_index, ntile(#{limit}) OVER (ORDER BY c.chunk_index) AS bucket
                FROM book_chunks c
                JOIN parse_jobs j ON j.user_id = c.user_id AND j.book_id = c.book_id
                WHERE c.user_id = #{userId} AND c.book_id = #{bookId}
                  AND j.status = 'READY' AND c.embedding_model = j.embedding_model
                  AND c.anchor_json ->> 'spineIndex' = CAST(#{spineIndex} AS text)
                <if test="maxChunkIndex != null">
                  AND c.chunk_index &lt;= #{maxChunkIndex}
                </if>
            ), samples AS (
                SELECT DISTINCT ON (bucket) id
                FROM chapter
                ORDER BY bucket, CASE WHEN bucket = #{limit} THEN -chunk_index ELSE chunk_index END
            )
            SELECT c.id, c.book_id, c.chunk_index, c.chapter_title, c.section_role, c.anchor_json, c.content
            FROM book_chunks c JOIN samples s ON s.id = c.id
            WHERE c.user_id = #{userId} AND c.book_id = #{bookId}
            ORDER BY c.chunk_index
            </script>
            """)
    List<BookChunk> sampleChapter(Long userId, Long bookId, int spineIndex, Integer maxChunkIndex, int limit);

    @Select("""
            <script>
            SELECT c.id, c.book_id, c.chunk_index, c.chapter_title, c.section_role, c.anchor_json, c.content
            FROM book_chunks c
            JOIN parse_jobs j ON j.user_id = c.user_id AND j.book_id = c.book_id
            WHERE c.user_id = #{userId} AND c.book_id = #{bookId}
              AND j.status = 'READY' AND c.embedding_model = j.embedding_model
              AND c.anchor_json ->> 'spineIndex' = CAST(#{spineIndex} AS text)
            <if test="maxChunkIndex != null">
              AND c.chunk_index &lt;= #{maxChunkIndex}
            </if>
            ORDER BY c.chunk_index
            </script>
            """)
    List<BookChunk> findChapterChunks(Long userId, Long bookId, int spineIndex, Integer maxChunkIndex);

    // A packed XHTML spine can contain multiple logical chapters, even with recurring titles.
    @Select("""
            SELECT COALESCE(MAX(prev.chunk_index) + 1, 0)
            FROM book_chunks cur
            JOIN parse_jobs j ON j.user_id = cur.user_id AND j.book_id = cur.book_id
                AND j.status = 'READY' AND cur.embedding_model = j.embedding_model
            LEFT JOIN book_chunks prev ON prev.user_id = cur.user_id AND prev.book_id = cur.book_id
                AND prev.chunk_index < cur.chunk_index AND prev.embedding_model = cur.embedding_model
                AND (prev.chapter_title IS DISTINCT FROM cur.chapter_title OR prev.section_role <> 'BODY'
                     OR prev.anchor_json ->> 'spineIndex' IS DISTINCT FROM cur.anchor_json ->> 'spineIndex')
            WHERE cur.user_id = #{userId} AND cur.book_id = #{bookId} AND cur.chunk_index = #{end}
                AND cur.anchor_json ->> 'spineIndex' = CAST(#{spineIndex} AS text) AND cur.section_role = 'BODY'
            GROUP BY cur.id
            """)
    Integer chapterStart(long userId, long bookId, int spineIndex, int end);

    @Select("""
            SELECT c.id, c.book_id, c.chunk_index, c.chapter_title, c.section_role, c.anchor_json, c.content
            FROM book_chunks c JOIN parse_jobs j ON j.user_id = c.user_id AND j.book_id = c.book_id
            WHERE c.user_id = #{userId} AND c.book_id = #{bookId}
              AND j.status = 'READY' AND c.embedding_model = j.embedding_model AND c.section_role = 'BODY'
              AND c.anchor_json ->> 'spineIndex' = CAST(#{spineIndex} AS text)
              AND c.chunk_index BETWEEN #{start} AND #{end}
            ORDER BY c.chunk_index
            """)
    List<BookChunk> chapterWindow(long userId, long bookId, int spineIndex, int start, int end);

    @Select("""
            <script>
            WITH scoped AS (
                SELECT c.id AS chunkId, c.book_id AS bookId, b.title AS bookTitle,
                       c.chunk_index, c.content, c.anchor_json AS anchorJson,
                       CASE WHEN strpos(lower(c.content), lower(#{query})) > 0 THEN 1 ELSE 0 END AS literal_hit,
                       word_similarity(lower(#{query}), lower(c.content)) AS trgm_score,
                       c.embedding &lt;=> (SELECT CAST(#{embedding} AS vector)) AS distance
                FROM book_chunks c
                JOIN books b ON b.id = c.book_id AND b.user_id = c.user_id
                JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
                WHERE c.user_id = #{userId}
                  <if test="sourceBookId != null">AND c.book_id != #{sourceBookId}</if>
                  AND c.embedding IS NOT NULL
                  AND c.embedding_model = #{model}
                  AND j.status = 'READY'
                  AND j.embedding_model = #{model}
            ), ranked AS (
                SELECT chunkId, bookId, bookTitle, chunk_index, content, anchorJson, literal_hit, distance,
                       row_number() OVER (ORDER BY distance ASC, bookId ASC, chunk_index ASC) AS vec_rank,
                       CASE WHEN trgm_score > 0.05
                            THEN row_number() OVER (ORDER BY trgm_score DESC, bookId ASC, chunk_index ASC)
                            ELSE NULL END AS lex_rank
                FROM scoped
            )
            SELECT chunkId, bookId, bookTitle, content, anchorJson
            FROM ranked
            ORDER BY
              (CASE WHEN literal_hit = 1 THEN 0.05 ELSE 0.0 END)
              + (1.0 / (60.0 + vec_rank))
              + COALESCE(1.0 / (60.0 + lex_rank), 0.0) DESC,
              distance ASC,
              bookId ASC,
              chunk_index ASC
            LIMIT #{limit}
            </script>
            """)
    List<CrossBookChunkRow> retrieveCrossBook(
            @Param("userId") Long userId,
            @Param("sourceBookId") Long sourceBookId,
            @Param("query") String query,
            @Param("embedding") String embedding,
            @Param("model") String model,
            @Param("limit") int limit);

    @Select("""
            <script>
            WITH scored AS (
                SELECT c.id AS chunkId, c.book_id AS bookId, b.title AS bookTitle,
                       c.chunk_index, c.content, c.anchor_json AS anchorJson,
                       CASE WHEN strpos(lower(c.content), lower(#{query})) > 0 THEN 1 ELSE 0 END AS literal_hit,
                       word_similarity(lower(#{query}), lower(c.content)) AS trgm_score
                FROM book_chunks c
                JOIN books b ON b.id = c.book_id AND b.user_id = c.user_id
                JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
                WHERE c.user_id = #{userId}
                  <if test="sourceBookId != null">AND c.book_id != #{sourceBookId}</if>
                  AND j.status = 'READY'
                  AND c.embedding_model = j.embedding_model
            )
            SELECT chunkId, bookId, bookTitle, content, anchorJson
            FROM scored
            WHERE literal_hit = 1 OR trgm_score >= 0.15
            ORDER BY literal_hit DESC, trgm_score DESC, bookId ASC, chunk_index ASC
            LIMIT #{limit}
            </script>
            """)
    List<CrossBookChunkRow> retrieveCrossBookLexical(
            @Param("userId") Long userId,
            @Param("sourceBookId") Long sourceBookId,
            @Param("query") String query,
            @Param("limit") int limit);

    @Select("""
            SELECT c.id AS chunkId, c.book_id AS bookId, b.title AS bookTitle,
                   c.content, c.anchor_json AS anchorJson
            FROM book_chunks c
            JOIN books b ON b.id = c.book_id AND b.user_id = c.user_id
            WHERE c.user_id = #{userId} AND c.id = #{chunkId}
            """)
    CrossBookChunkRow findWithBook(
            @Param("userId") Long userId,
            @Param("chunkId") Long chunkId);

    @Select("""
            <script>
            WITH scoped AS (
                SELECT c.id, c.chunk_index, c.anchor_json ->> 'spineIndex' AS spine_index,
                       CASE WHEN strpos(lower(c.content), lower(#{query})) > 0 THEN 1 ELSE 0 END AS literal_hit,
                       word_similarity(lower(#{query}), lower(c.content)) AS trgm_score,
                       c.embedding &lt;=> (SELECT CAST(#{embedding} AS vector)) AS distance
                FROM book_chunks c
                JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
                WHERE c.user_id = #{userId} AND c.book_id = #{bookId}
                  AND c.embedding IS NOT NULL
                  AND c.embedding_model = #{model}
                  AND j.status = 'READY' AND j.embedding_model = #{model}
                <if test="maxChunkIndex != null">
                  AND c.chunk_index &lt;= #{maxChunkIndex}
                  AND (
                    c.section_role = 'BODY'
                    OR c.anchor_json ->> 'spineIndex' = (
                      SELECT bcur.anchor_json ->> 'spineIndex'
                      FROM book_chunks bcur
                      WHERE bcur.user_id = #{userId} AND bcur.book_id = #{bookId}
                        AND bcur.chunk_index = #{maxChunkIndex}
                      LIMIT 1
                    )
                  )
                </if>
            ), ranked AS (
                SELECT id, chunk_index, spine_index, literal_hit, distance,
                       row_number() OVER (ORDER BY distance ASC, chunk_index ASC) AS vec_rank,
                       CASE WHEN trgm_score > 0.05
                            THEN row_number() OVER (ORDER BY trgm_score DESC, chunk_index ASC)
                            ELSE NULL END AS lex_rank
                FROM scoped
            ), candidates AS (
                SELECT id, chunk_index, spine_index, distance,
                       (CASE WHEN literal_hit = 1 THEN 0.05 ELSE 0.0 END)
                       + (1.0 / (60.0 + vec_rank))
                       + COALESCE(1.0 / (60.0 + lex_rank), 0.0) AS rrf_score
                FROM ranked
                ORDER BY rrf_score DESC, distance ASC, chunk_index ASC
                LIMIT #{limit}
            ), matches AS (
                SELECT *, row_number() OVER (
                    ORDER BY rrf_score DESC, distance ASC, chunk_index ASC
                ) AS match_rank
                FROM candidates
            )
            SELECT n.id, n.book_id, n.chunk_index, n.chapter_title, n.section_role, n.anchor_json, n.content
            FROM book_chunks n
            JOIN matches m ON n.chunk_index BETWEEN m.chunk_index - 1 AND m.chunk_index + 1
                          AND n.anchor_json ->> 'spineIndex' = m.spine_index
            WHERE n.user_id = #{userId} AND n.book_id = #{bookId}
              AND n.embedding_model = #{model}
            <if test="maxChunkIndex != null">
              AND n.chunk_index &lt;= #{maxChunkIndex}
            </if>
            GROUP BY n.id
            ORDER BY min(m.match_rank), n.chunk_index
            </script>
            """)
    List<BookChunk> retrieve(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId,
            @Param("query") String query,
            @Param("embedding") String embedding,
            @Param("model") String model,
            @Param("limit") int limit,
            @Param("maxChunkIndex") Integer maxChunkIndex);

    @Select("""
            <script>
            WITH vec_hits AS (
                SELECT c.id, c.chunk_index, c.anchor_json ->> 'spineIndex' AS spine_index,
                       c.embedding &lt;=&gt; (SELECT CAST(#{embedding} AS vector)) AS distance,
                       row_number() OVER (
                           ORDER BY c.embedding &lt;=&gt; (SELECT CAST(#{embedding} AS vector)) ASC, c.chunk_index ASC
                       ) AS vec_rank
                FROM book_chunks c
                JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
                WHERE c.user_id = #{userId} AND c.book_id = #{bookId}
                  AND c.embedding IS NOT NULL
                  AND c.embedding_model = #{model}
                  AND j.status = 'READY' AND j.embedding_model = #{model}
                <if test="maxChunkIndex != null">
                  AND c.chunk_index &lt;= #{maxChunkIndex}
                  AND (
                    c.section_role = 'BODY'
                    OR c.anchor_json ->> 'spineIndex' = (
                      SELECT bcur.anchor_json ->> 'spineIndex'
                      FROM book_chunks bcur
                      WHERE bcur.user_id = #{userId} AND bcur.book_id = #{bookId}
                        AND bcur.chunk_index = #{maxChunkIndex}
                      LIMIT 1
                    )
                  )
                </if>
                ORDER BY distance ASC, c.chunk_index ASC
                LIMIT GREATEST(#{limit} * 4, 24)
            ), lex_hits AS (
                SELECT c.id, c.chunk_index, c.anchor_json ->> 'spineIndex' AS spine_index,
                       CASE WHEN strpos(lower(c.content), lower(#{rawQuery})) &gt; 0 THEN 1 ELSE 0 END AS literal_hit,
                       pgroonga_score(c.tableoid, c.ctid) AS lex_score,
                       row_number() OVER (
                           ORDER BY pgroonga_score(c.tableoid, c.ctid) DESC,
                                    (strpos(lower(c.content), lower(#{rawQuery})) &gt; 0) DESC,
                                    c.chunk_index ASC
                       ) AS lex_rank
                FROM book_chunks c
                JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
                WHERE c.user_id = #{userId} AND c.book_id = #{bookId}
                  AND c.embedding_model = #{model}
                  AND j.status = 'READY' AND j.embedding_model = #{model}
                  AND #{pgroongaQuery} &lt;&gt; ''
                  AND c.content &amp;@~ #{pgroongaQuery}
                <if test="maxChunkIndex != null">
                  AND c.chunk_index &lt;= #{maxChunkIndex}
                  AND (
                    c.section_role = 'BODY'
                    OR c.anchor_json ->> 'spineIndex' = (
                      SELECT bcur.anchor_json ->> 'spineIndex'
                      FROM book_chunks bcur
                      WHERE bcur.user_id = #{userId} AND bcur.book_id = #{bookId}
                        AND bcur.chunk_index = #{maxChunkIndex}
                      LIMIT 1
                    )
                  )
                </if>
                ORDER BY lex_score DESC, literal_hit DESC, c.chunk_index ASC
                LIMIT GREATEST(#{limit} * 4, 24)
            ), candidates AS (
                SELECT COALESCE(v.id, l.id) AS id,
                       COALESCE(v.chunk_index, l.chunk_index) AS chunk_index,
                       COALESCE(v.spine_index, l.spine_index) AS spine_index,
                       COALESCE(v.distance, 2.0) AS distance,
                       (CASE WHEN COALESCE(l.literal_hit, 0) = 1 THEN 0.05 ELSE 0.0 END)
                       + COALESCE(1.0 / (60.0 + v.vec_rank), 0.0)
                       + COALESCE(1.0 / (60.0 + l.lex_rank), 0.0) AS rrf_score
                FROM vec_hits v
                FULL OUTER JOIN lex_hits l ON l.id = v.id
                ORDER BY rrf_score DESC, distance ASC, chunk_index ASC
                LIMIT #{limit}
            ), matches AS (
                SELECT *, row_number() OVER (
                    ORDER BY rrf_score DESC, distance ASC, chunk_index ASC
                ) AS match_rank
                FROM candidates
            )
            SELECT n.id, n.book_id, n.chunk_index, n.chapter_title, n.section_role, n.anchor_json, n.content,
                   min(m.match_rank) FILTER (WHERE n.id = m.id) AS direct_rank
            FROM book_chunks n
            JOIN matches m ON n.chunk_index BETWEEN m.chunk_index - 1 AND m.chunk_index + 1
                          AND n.anchor_json ->> 'spineIndex' = m.spine_index
            WHERE n.user_id = #{userId} AND n.book_id = #{bookId}
              AND n.embedding_model = #{model}
            <if test="maxChunkIndex != null">
              AND n.chunk_index &lt;= #{maxChunkIndex}
            </if>
            GROUP BY n.id
            ORDER BY min(m.match_rank), n.chunk_index
            </script>
            """)
    List<BookChunk> retrievePgroonga(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId,
            @Param("rawQuery") String rawQuery,
            @Param("pgroongaQuery") String pgroongaQuery,
            @Param("embedding") String embedding,
            @Param("model") String model,
            @Param("limit") int limit,
            @Param("maxChunkIndex") Integer maxChunkIndex);

    @Select("""
            <script>
            WITH candidates AS (
                SELECT c.id, c.chunk_index, c.anchor_json ->> 'spineIndex' AS spine_index,
                       CASE WHEN strpos(lower(c.content), lower(#{rawQuery})) &gt; 0 THEN 1 ELSE 0 END AS literal_hit,
                       pgroonga_score(c.tableoid, c.ctid) AS lex_score
                FROM book_chunks c
                JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
                WHERE c.user_id = #{userId} AND c.book_id = #{bookId}
                  AND j.status = 'READY' AND c.embedding_model = j.embedding_model
                  AND #{pgroongaQuery} &lt;&gt; ''
                  AND c.content &amp;@~ #{pgroongaQuery}
                <if test="maxChunkIndex != null">
                  AND c.chunk_index &lt;= #{maxChunkIndex}
                  AND (
                    c.section_role = 'BODY'
                    OR c.anchor_json ->> 'spineIndex' = (
                      SELECT bcur.anchor_json ->> 'spineIndex'
                      FROM book_chunks bcur
                      WHERE bcur.user_id = #{userId} AND bcur.book_id = #{bookId}
                        AND bcur.chunk_index = #{maxChunkIndex}
                      LIMIT 1
                    )
                  )
                </if>
                ORDER BY literal_hit DESC, lex_score DESC, c.chunk_index ASC
                LIMIT #{limit}
            ), matches AS (
                SELECT *, row_number() OVER (
                    ORDER BY literal_hit DESC, lex_score DESC, chunk_index ASC
                ) AS match_rank
                FROM candidates
            )
            SELECT n.id, n.book_id, n.chunk_index, n.chapter_title, n.section_role, n.anchor_json, n.content
            FROM book_chunks n
            JOIN parse_jobs j ON j.book_id = n.book_id AND j.user_id = n.user_id
            JOIN matches m ON n.chunk_index BETWEEN m.chunk_index - 1 AND m.chunk_index + 1
                          AND n.anchor_json ->> 'spineIndex' = m.spine_index
            WHERE n.user_id = #{userId} AND n.book_id = #{bookId}
              AND j.status = 'READY' AND n.embedding_model = j.embedding_model
            <if test="maxChunkIndex != null">
              AND n.chunk_index &lt;= #{maxChunkIndex}
            </if>
            GROUP BY n.id
            ORDER BY min(m.match_rank), n.chunk_index
            </script>
            """)
    List<BookChunk> retrievePgroongaLexical(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId,
            @Param("rawQuery") String rawQuery,
            @Param("pgroongaQuery") String pgroongaQuery,
            @Param("limit") int limit,
            @Param("maxChunkIndex") Integer maxChunkIndex);

    @Select("""
            <script>
            WITH scored AS (
                SELECT c.id, c.chunk_index, c.anchor_json ->> 'spineIndex' AS spine_index,
                       CASE WHEN strpos(lower(c.content), lower(#{query})) &gt; 0 THEN 1 ELSE 0 END AS literal_hit,
                       word_similarity(lower(#{query}), lower(c.content)) AS trgm_score
                FROM book_chunks c
                JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
                WHERE c.user_id = #{userId} AND c.book_id = #{bookId}
                  AND j.status = 'READY' AND c.embedding_model = j.embedding_model
                <if test="maxChunkIndex != null">
                  AND c.chunk_index &lt;= #{maxChunkIndex}
                  AND (
                    c.section_role = 'BODY'
                    OR c.anchor_json ->> 'spineIndex' = (
                      SELECT bcur.anchor_json ->> 'spineIndex'
                      FROM book_chunks bcur
                      WHERE bcur.user_id = #{userId} AND bcur.book_id = #{bookId}
                        AND bcur.chunk_index = #{maxChunkIndex}
                      LIMIT 1
                    )
                  )
                </if>
            ), candidates AS (
                SELECT id, chunk_index, spine_index, literal_hit, trgm_score
                FROM scored
                WHERE literal_hit = 1 OR trgm_score &gt;= 0.1
                ORDER BY literal_hit DESC, trgm_score DESC, chunk_index ASC
                LIMIT #{limit}
            ), matches AS (
                SELECT *, row_number() OVER (
                    ORDER BY literal_hit DESC, trgm_score DESC, chunk_index ASC
                ) AS match_rank
                FROM candidates
            )
            SELECT n.id, n.book_id, n.chunk_index, n.chapter_title, n.section_role, n.anchor_json, n.content
            FROM book_chunks n
            JOIN parse_jobs j ON j.book_id = n.book_id AND j.user_id = n.user_id
            JOIN matches m ON n.chunk_index BETWEEN m.chunk_index - 1 AND m.chunk_index + 1
                          AND n.anchor_json ->> 'spineIndex' = m.spine_index
            WHERE n.user_id = #{userId} AND n.book_id = #{bookId}
              AND j.status = 'READY' AND n.embedding_model = j.embedding_model
            <if test="maxChunkIndex != null">
              AND n.chunk_index &lt;= #{maxChunkIndex}
            </if>
            GROUP BY n.id
            ORDER BY min(m.match_rank), n.chunk_index
            </script>
            """)
    List<BookChunk> retrieveLexical(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId,
            @Param("query") String query,
            @Param("limit") int limit,
            @Param("maxChunkIndex") Integer maxChunkIndex);

    @Select("""
            <script>
            WITH vec_hits AS (
                SELECT c.id AS chunkId, c.book_id AS bookId, b.title AS bookTitle,
                       c.chunk_index, c.content, c.anchor_json AS anchorJson,
                       c.embedding &lt;=&gt; (SELECT CAST(#{embedding} AS vector)) AS distance,
                       row_number() OVER (
                           ORDER BY c.embedding &lt;=&gt; (SELECT CAST(#{embedding} AS vector)) ASC, c.book_id ASC, c.chunk_index ASC
                       ) AS vec_rank
                FROM book_chunks c
                JOIN books b ON b.id = c.book_id AND b.user_id = c.user_id
                JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
                WHERE c.user_id = #{userId}
                  <if test="sourceBookId != null">AND c.book_id != #{sourceBookId}</if>
                  AND c.embedding IS NOT NULL
                  AND c.embedding_model = #{model}
                  AND j.status = 'READY'
                  AND j.embedding_model = #{model}
                ORDER BY distance ASC, c.book_id ASC, c.chunk_index ASC
                LIMIT GREATEST(#{limit} * 4, 24)
            ), lex_hits AS (
                SELECT c.id AS chunkId, c.book_id AS bookId, b.title AS bookTitle,
                       c.chunk_index, c.content, c.anchor_json AS anchorJson,
                       CASE WHEN strpos(lower(c.content), lower(#{rawQuery})) &gt; 0 THEN 1 ELSE 0 END AS literal_hit,
                       pgroonga_score(c.tableoid, c.ctid) AS lex_score,
                       row_number() OVER (
                           ORDER BY pgroonga_score(c.tableoid, c.ctid) DESC,
                                    (strpos(lower(c.content), lower(#{rawQuery})) &gt; 0) DESC,
                                    c.book_id ASC, c.chunk_index ASC
                       ) AS lex_rank
                FROM book_chunks c
                JOIN books b ON b.id = c.book_id AND b.user_id = c.user_id
                JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
                WHERE c.user_id = #{userId}
                  <if test="sourceBookId != null">AND c.book_id != #{sourceBookId}</if>
                  AND j.status = 'READY'
                  AND c.embedding_model = j.embedding_model
                  AND #{pgroongaQuery} &lt;&gt; ''
                  AND c.content &amp;@~ #{pgroongaQuery}
                ORDER BY lex_score DESC, literal_hit DESC, c.book_id ASC, c.chunk_index ASC
                LIMIT GREATEST(#{limit} * 4, 24)
            )
            SELECT COALESCE(v.chunkId, l.chunkId) AS chunkId,
                   COALESCE(v.bookId, l.bookId) AS bookId,
                   COALESCE(v.bookTitle, l.bookTitle) AS bookTitle,
                   COALESCE(v.content, l.content) AS content,
                   COALESCE(v.anchorJson, l.anchorJson) AS anchorJson
            FROM vec_hits v
            FULL OUTER JOIN lex_hits l ON l.chunkId = v.chunkId
            ORDER BY
              (CASE WHEN COALESCE(l.literal_hit, 0) = 1 THEN 0.05 ELSE 0.0 END)
              + COALESCE(1.0 / (60.0 + v.vec_rank), 0.0)
              + COALESCE(1.0 / (60.0 + l.lex_rank), 0.0) DESC,
              COALESCE(v.distance, 2.0) ASC,
              COALESCE(v.bookId, l.bookId) ASC,
              COALESCE(v.chunk_index, l.chunk_index) ASC
            LIMIT #{limit}
            </script>
            """)
    List<CrossBookChunkRow> retrieveCrossBookPgroonga(
            @Param("userId") Long userId,
            @Param("sourceBookId") Long sourceBookId,
            @Param("rawQuery") String rawQuery,
            @Param("pgroongaQuery") String pgroongaQuery,
            @Param("embedding") String embedding,
            @Param("model") String model,
            @Param("limit") int limit);

    @Select("""
            <script>
            SELECT c.id AS chunkId, c.book_id AS bookId, b.title AS bookTitle,
                   c.content, c.anchor_json AS anchorJson
            FROM book_chunks c
            JOIN books b ON b.id = c.book_id AND b.user_id = c.user_id
            JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
            WHERE c.user_id = #{userId}
              <if test="sourceBookId != null">AND c.book_id != #{sourceBookId}</if>
              AND j.status = 'READY'
              AND c.embedding_model = j.embedding_model
              AND #{pgroongaQuery} &lt;&gt; ''
              AND c.content &amp;@~ #{pgroongaQuery}
            ORDER BY (strpos(lower(c.content), lower(#{rawQuery})) &gt; 0) DESC,
                     pgroonga_score(c.tableoid, c.ctid) DESC,
                     c.book_id ASC, c.chunk_index ASC
            LIMIT #{limit}
            </script>
            """)
    List<CrossBookChunkRow> retrieveCrossBookPgroongaLexical(
            @Param("userId") Long userId,
            @Param("sourceBookId") Long sourceBookId,
            @Param("rawQuery") String rawQuery,
            @Param("pgroongaQuery") String pgroongaQuery,
            @Param("limit") int limit);

    /**
     * Spoiler-safe first-mention lookup: returns the earliest and most recent narrative mentions
     * of a character, place or term strictly at or before {@code maxChunkIndex}, ordered in reading order.
     */
    @Select("""
            <script>
            WITH hits AS (
                SELECT c.id, c.book_id, c.chunk_index, c.chapter_title, c.section_role, c.anchor_json, c.content
                FROM book_chunks c
                JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
                WHERE c.user_id = #{userId} AND c.book_id = #{bookId}
                  AND j.status = 'READY' AND c.embedding_model = j.embedding_model
                  AND strpos(lower(c.content), lower(#{term})) &gt; 0
                <if test="maxChunkIndex != null">
                  AND c.chunk_index &lt;= #{maxChunkIndex}
                  AND (
                    c.section_role = 'BODY'
                    OR c.anchor_json ->> 'spineIndex' = (
                      SELECT bcur.anchor_json ->> 'spineIndex'
                      FROM book_chunks bcur
                      WHERE bcur.user_id = #{userId} AND bcur.book_id = #{bookId}
                        AND bcur.chunk_index = #{maxChunkIndex}
                      LIMIT 1
                    )
                  )
                </if>
            ), earliest AS (
                SELECT * FROM hits ORDER BY chunk_index ASC LIMIT #{earliestLimit}
            ), recent AS (
                SELECT * FROM hits ORDER BY chunk_index DESC LIMIT #{recentLimit}
            ), combined AS (
                SELECT * FROM earliest
                UNION
                SELECT * FROM recent
            )
            SELECT id, book_id, chunk_index, chapter_title, section_role, anchor_json, content
            FROM combined
            ORDER BY chunk_index ASC
            </script>
            """)
    List<BookChunk> findFirstMentions(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId,
            @Param("term") String term,
            @Param("maxChunkIndex") Integer maxChunkIndex,
            @Param("earliestLimit") int earliestLimit,
            @Param("recentLimit") int recentLimit);

    record SpineChunkPositionRow(int chunkIndex, String content) {
    }

    @Select("""
            SELECT c.chunk_index AS chunkIndex, c.content
            FROM book_chunks c
            JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
            WHERE c.user_id = #{userId} AND c.book_id = #{bookId}
              AND j.status = 'READY' AND c.embedding_model = j.embedding_model
              AND c.anchor_json ->> 'spineIndex' = CAST(#{spineIndex} AS text)
            ORDER BY c.chunk_index ASC
            """)
    List<SpineChunkPositionRow> findSpineChunksForPosition(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId,
            @Param("spineIndex") int spineIndex);

    @Select("""
            SELECT MAX(c.chunk_index)
            FROM book_chunks c
            JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
            WHERE c.user_id = #{userId} AND c.book_id = #{bookId}
              AND j.status = 'READY' AND c.embedding_model = j.embedding_model
              AND (c.anchor_json ->> 'spineIndex') ~ '^[0-9]+$'
              AND (c.anchor_json ->> 'spineIndex')::INTEGER <= #{spineIndex}
            """)
    Integer findMaxChunkIndexUpToSpine(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId,
            @Param("spineIndex") int spineIndex);
}
