package com.readingagent.modules.note.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.readingagent.modules.note.model.entity.ReadingNote;
import com.readingagent.modules.note.model.vo.NoteWithBookVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface NoteMapper extends BaseMapper<ReadingNote> {

    @Select("""
            <script>
            SELECT
                n.id,
                n.book_id,
                b.title AS book_title,
                n.cfi,
                n.quote,
                n.content,
                n.created_at,
                n.updated_at
            FROM reading_notes n
            JOIN books b ON b.id = n.book_id AND b.user_id = n.user_id
            WHERE n.user_id = #{userId}
            <if test="bookId != null">
                AND n.book_id = #{bookId}
            </if>
            <if test="keyword != null and keyword != ''">
                AND (
                    n.content ILIKE CONCAT('%', #{keyword}, '%')
                    OR n.quote ILIKE CONCAT('%', #{keyword}, '%')
                    OR b.title ILIKE CONCAT('%', #{keyword}, '%')
                )
            </if>
            ORDER BY n.created_at DESC, n.id DESC
            </script>
            """)
    Page<NoteWithBookVO> selectGlobalPage(
            Page<NoteWithBookVO> page,
            @Param("userId") Long userId,
            @Param("bookId") Long bookId,
            @Param("keyword") String keyword);
}
