package com.readingagent.modules.note.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.readingagent.modules.note.model.entity.ReadingNote;
import com.readingagent.modules.note.model.vo.NoteWithBookVO;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface NoteMapper extends BaseMapper<ReadingNote> {

    @Select("""
            SELECT rn.id, rn.book_id AS bookId, b.title AS bookTitle,
                   rn.cfi AS cfiRange, rn.chapter_title AS chapterTitle,
                   rn.quote AS quoteText, rn.content AS noteContent,
                   rn.color, rn.created_at AS createdAt
            FROM reading_notes rn
            JOIN books b ON b.id = rn.book_id AND b.user_id = rn.user_id
            WHERE rn.user_id = #{userId} AND rn.id = #{noteId}
            """)
    NoteWithBookVO findWithBook(
            @Param("userId") Long userId,
            @Param("noteId") Long noteId);

    @Select("""
            SELECT rn.id, rn.book_id AS bookId, b.title AS bookTitle,
                   rn.cfi AS cfiRange, rn.chapter_title AS chapterTitle,
                   rn.quote AS quoteText, rn.content AS noteContent,
                   rn.color, rn.created_at AS createdAt
            FROM reading_notes rn
            JOIN books b ON b.id = rn.book_id AND b.user_id = rn.user_id
            WHERE rn.user_id = #{userId}
              AND rn.book_id = #{sourceBookId}
              AND rn.id <> #{sourceNoteId}
            ORDER BY rn.created_at DESC, rn.id DESC
            LIMIT #{limit}
            """)
    List<NoteWithBookVO> findRecentSameBookNotes(
            @Param("userId") Long userId,
            @Param("sourceNoteId") Long sourceNoteId,
            @Param("sourceBookId") Long sourceBookId,
            @Param("limit") int limit);

    @Select("""
            SELECT rn.id, rn.book_id AS bookId, b.title AS bookTitle,
                   rn.cfi AS cfiRange, rn.chapter_title AS chapterTitle,
                   rn.quote AS quoteText, rn.content AS noteContent,
                   rn.color, rn.created_at AS createdAt
            FROM reading_notes rn
            JOIN books b ON b.id = rn.book_id AND b.user_id = rn.user_id
            WHERE rn.user_id = #{userId}
              AND rn.book_id <> #{sourceBookId}
              AND rn.id <> #{sourceNoteId}
            ORDER BY rn.created_at DESC, rn.id DESC
            LIMIT #{limit}
            """)
    List<NoteWithBookVO> findRecentOtherBookNotes(
            @Param("userId") Long userId,
            @Param("sourceNoteId") Long sourceNoteId,
            @Param("sourceBookId") Long sourceBookId,
            @Param("limit") int limit);

    @Select("""
            <script>
            SELECT
                rn.id AS id,
                rn.book_id AS bookId,
                b.title AS bookTitle,
                rn.cfi AS cfiRange,
                rn.chapter_title AS chapterTitle,
                rn.quote AS quoteText,
                rn.content AS noteContent,
                rn.color AS color,
                rn.created_at AS createdAt
            FROM reading_notes rn
            JOIN books b ON b.id = rn.book_id AND b.user_id = rn.user_id
            WHERE rn.user_id = #{userId}
            <if test="bookId != null">
                AND rn.book_id = #{bookId}
            </if>
            <if test="color != null">
                AND rn.color = #{color}
            </if>
            <if test="keyword != null">
                AND (
                    rn.quote ILIKE CONCAT('%', #{keyword}, '%')
                    OR rn.content ILIKE CONCAT('%', #{keyword}, '%')
                    OR rn.chapter_title ILIKE CONCAT('%', #{keyword}, '%')
                    OR b.title ILIKE CONCAT('%', #{keyword}, '%')
                )
            </if>
            ORDER BY rn.created_at DESC, rn.id DESC
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<NoteWithBookVO> searchNotes(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId,
            @Param("color") String color,
            @Param("keyword") String keyword,
            @Param("limit") int limit,
            @Param("offset") long offset);

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM reading_notes rn
            JOIN books b ON b.id = rn.book_id AND b.user_id = rn.user_id
            WHERE rn.user_id = #{userId}
            <if test="bookId != null">
                AND rn.book_id = #{bookId}
            </if>
            <if test="color != null">
                AND rn.color = #{color}
            </if>
            <if test="keyword != null">
                AND (
                    rn.quote ILIKE CONCAT('%', #{keyword}, '%')
                    OR rn.content ILIKE CONCAT('%', #{keyword}, '%')
                    OR rn.chapter_title ILIKE CONCAT('%', #{keyword}, '%')
                    OR b.title ILIKE CONCAT('%', #{keyword}, '%')
                )
            </if>
            </script>
            """)
    long countNotes(
            @Param("userId") Long userId,
            @Param("bookId") Long bookId,
            @Param("color") String color,
            @Param("keyword") String keyword);
}
