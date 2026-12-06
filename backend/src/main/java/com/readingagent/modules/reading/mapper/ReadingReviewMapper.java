package com.readingagent.modules.reading.mapper;

import java.time.LocalDate;
import java.util.UUID;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ReadingReviewMapper {
    // A crashed request can be replaced after its model deadline.
    @Insert("""
            INSERT INTO reading_reviews (user_id, start_date, end_date, input_hash, generation_id, expires_at)
            VALUES (#{userId}, #{start}, #{end}, #{hash}, #{generationId},
                    now() + #{timeoutMs} * interval '1 millisecond')
            ON CONFLICT (user_id, start_date, end_date) DO UPDATE
            SET input_hash = excluded.input_hash, generation_id = excluded.generation_id,
                expires_at = excluded.expires_at, reflection = NULL
            WHERE (reading_reviews.reflection IS NOT NULL AND reading_reviews.input_hash <> excluded.input_hash)
               OR (reading_reviews.reflection IS NULL AND reading_reviews.expires_at <= now())
            """)
    int claim(Long userId, LocalDate start, LocalDate end, byte[] hash, UUID generationId, long timeoutMs);

    @Select("""
            SELECT reflection FROM reading_reviews
            WHERE user_id = #{userId} AND start_date = #{start} AND end_date = #{end} AND input_hash = #{hash}
            """)
    String find(Long userId, LocalDate start, LocalDate end, byte[] hash);

    @Update("""
            UPDATE reading_reviews SET reflection = #{reflection}
            WHERE user_id = #{userId} AND generation_id = #{generationId}
            """)
    int complete(Long userId, UUID generationId, String reflection);

    @Delete("DELETE FROM reading_reviews WHERE user_id = #{userId} AND generation_id = #{generationId}")
    void release(Long userId, UUID generationId);
}
