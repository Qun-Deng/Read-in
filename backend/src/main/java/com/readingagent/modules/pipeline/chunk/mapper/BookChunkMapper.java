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
            SELECT c.id, c.book_id, c.anchor_json, c.content
            FROM book_chunks c JOIN samples s ON s.id = c.id
            WHERE c.user_id = #{userId} AND c.book_id = #{bookId}
            ORDER BY c.chunk_index
            </script>
            """)
    List<BookChunk> sampleChapter(Long userId, Long bookId, int spineIndex, Integer maxChunkIndex, int limit);

    @Select("""
            <script>
            SELECT c.id AS chunkId, c.book_id AS bookId, b.title AS bookTitle,
                   c.content, c.anchor_json AS anchorJson
            FROM book_chunks c
            JOIN books b ON b.id = c.book_id AND b.user_id = c.user_id
            JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
            WHERE c.user_id = #{userId}
              <if test="sourceBookId != null">AND c.book_id != #{sourceBookId}</if>
              AND c.embedding_model = #{model}
              AND j.status = 'READY'
              AND j.embedding_model = #{model}
            ORDER BY
              CASE WHEN strpos(lower(c.content), lower(#{query})) > 0 THEN 0 ELSE 1 END,
              c.embedding &lt;=> CAST(#{embedding} AS vector),
              c.book_id,
              c.chunk_index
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
            WITH candidates AS (
                SELECT c.id, c.chunk_index, c.anchor_json ->> 'spineIndex' AS spine_index,
                       CASE WHEN strpos(lower(c.content), lower(#{query})) > 0
                            THEN 0 ELSE 1 END AS keyword_priority,
                       c.embedding &lt;=> CAST(#{embedding} AS vector) AS distance
                FROM book_chunks c
                JOIN parse_jobs j ON j.book_id = c.book_id AND j.user_id = c.user_id
                WHERE c.user_id = #{userId} AND c.book_id = #{bookId}
                  AND c.embedding_model = #{model}
                  AND j.status = 'READY' AND j.embedding_model = #{model}
                <if test="maxChunkIndex != null">
                  AND c.chunk_index &lt;= #{maxChunkIndex}
                </if>
                ORDER BY keyword_priority, distance, c.chunk_index
                LIMIT #{limit}
            ), matches AS (
                SELECT *, row_number() OVER (
                    ORDER BY keyword_priority, distance, chunk_index
                ) AS match_rank
                FROM candidates
            )
            SELECT n.id, n.book_id, n.chunk_index, n.chapter_title, n.anchor_json, n.content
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
}
