package com.readingagent.modules.reflection.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.readingagent.modules.reflection.model.entity.ReadingReflection;
import com.readingagent.modules.reflection.model.vo.ReflectionVO;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ReflectionMapper extends BaseMapper<ReadingReflection> {

    String COLUMNS = """
            rr.id, rr.book_id AS bookId, b.title AS bookTitle, rr.spine_index AS spineIndex,
            rr.chapter_title AS chapterTitle, rr.content, rr.created_at AS createdAt,
            rr.updated_at AS updatedAt
            """;

    @Select("SELECT " + COLUMNS + """
            FROM reading_reflections rr
            JOIN books b ON b.id = rr.book_id AND b.user_id = rr.user_id
            WHERE rr.user_id = #{userId} AND rr.id = #{id}
            """)
    ReflectionVO findOwned(@Param("userId") Long userId, @Param("id") Long id);

    @Select("<script>SELECT " + COLUMNS + """
            FROM reading_reflections rr
            JOIN books b ON b.id = rr.book_id AND b.user_id = rr.user_id
            WHERE rr.user_id = #{userId}
            <if test="bookId != null"> AND rr.book_id = #{bookId} </if>
            ORDER BY rr.created_at DESC, rr.id DESC
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<ReflectionVO> listOwned(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId,
            @Param("limit") int limit,
            @Param("offset") long offset);

    @Select("<script>SELECT COUNT(*) FROM reading_reflections rr WHERE rr.user_id = #{userId}"
            + "<if test=\"bookId != null\"> AND rr.book_id = #{bookId} </if></script>")
    long countOwned(@Param("userId") Long userId, @Param("bookId") Long bookId);
}
