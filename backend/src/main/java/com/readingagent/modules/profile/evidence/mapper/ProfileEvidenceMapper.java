package com.readingagent.modules.profile.evidence.mapper;

import com.readingagent.modules.profile.evidence.model.BookEngagementEvidence;
import com.readingagent.modules.profile.evidence.model.ProfileEchoEvidence;
import com.readingagent.modules.profile.evidence.model.ProfileNoteEvidence;
import com.readingagent.modules.profile.evidence.model.ReadingSessionEvidence;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ProfileEvidenceMapper {

    record ReadingTotalsRow(Long totalSessions, Integer activeDays, Double averageSessionSeconds) {
    }

    record PreferredHourRow(Integer hour) {
    }

    @Select("""
            SELECT COUNT(*) AS total_sessions,
                   COUNT(DISTINCT read_date) AS active_days,
                   COALESCE(AVG(duration_seconds), 0) AS average_session_seconds
            FROM reading_sessions
            WHERE user_id = #{userId}
            """)
    ReadingTotalsRow readingTotals(@Param("userId") Long userId);

    @Select("""
            SELECT EXTRACT(HOUR FROM local_started_at)::int AS hour
            FROM reading_sessions
            WHERE user_id = #{userId} AND local_started_at IS NOT NULL
            GROUP BY EXTRACT(HOUR FROM local_started_at)
            ORDER BY SUM(duration_seconds) DESC, hour ASC
            LIMIT 1
            """)
    PreferredHourRow preferredHour(@Param("userId") Long userId);

    @Select("""
            SELECT id AS session_id, book_id, duration_seconds, read_date, local_started_at
            FROM reading_sessions
            WHERE user_id = #{userId}
            ORDER BY duration_seconds DESC, started_at DESC, id DESC
            LIMIT #{limit}
            """)
    List<ReadingSessionEvidence> recentStrongSessions(
            @Param("userId") Long userId,
            @Param("limit") int limit);

    @Select("""
            WITH session_totals AS (
                SELECT book_id, SUM(duration_seconds) AS reading_seconds
                FROM reading_sessions
                WHERE user_id = #{userId}
                GROUP BY book_id
            ), note_totals AS (
                SELECT book_id, COUNT(*) AS note_count
                FROM reading_notes
                WHERE user_id = #{userId}
                GROUP BY book_id
            ), echo_totals AS (
                SELECT source_book_id AS book_id, COUNT(*) AS saved_echo_count
                FROM knowledge_links
                WHERE user_id = #{userId} AND removed_at IS NULL AND source_book_id <> target_book_id
                GROUP BY source_book_id
            )
            SELECT b.id AS book_id, b.title, b.reading_status,
                   COALESCE(st.reading_seconds, 0) AS reading_seconds,
                   COALESCE(rp.progress_percent, 0) AS progress_percent,
                   COALESCE(nt.note_count, 0) AS note_count,
                   COALESCE(et.saved_echo_count, 0) AS saved_echo_count
            FROM books b
            LEFT JOIN session_totals st ON st.book_id = b.id
            LEFT JOIN reading_progress rp ON rp.book_id = b.id AND rp.user_id = b.user_id
            LEFT JOIN note_totals nt ON nt.book_id = b.id
            LEFT JOIN echo_totals et ON et.book_id = b.id
            WHERE b.user_id = #{userId}
            ORDER BY reading_seconds DESC, note_count DESC, b.updated_at DESC, b.id DESC
            LIMIT #{limit}
            """)
    List<BookEngagementEvidence> books(
            @Param("userId") Long userId,
            @Param("limit") int limit);

    @Select("""
            SELECT rn.id AS note_id, rn.book_id, b.title AS book_title,
                   rn.chapter_title, rn.quote AS quote_text, rn.content AS note_content,
                   rn.color, rn.created_at
            FROM reading_notes rn
            JOIN books b ON b.id = rn.book_id AND b.user_id = rn.user_id
            WHERE rn.user_id = #{userId}
            ORDER BY rn.created_at DESC, rn.id DESC
            LIMIT #{limit}
            """)
    List<ProfileNoteEvidence> recentNotes(
            @Param("userId") Long userId,
            @Param("limit") int limit);

    @Select("""
            SELECT l.id AS echo_id, l.relation_type, l.explanation,
                   source_book.title AS source_book_title,
                   target_book.title AS candidate_book_title
            FROM knowledge_links l
            JOIN books source_book
              ON source_book.id = l.source_book_id AND source_book.user_id = l.user_id
            JOIN books target_book
              ON target_book.id = l.target_book_id AND target_book.user_id = l.user_id
            WHERE l.user_id = #{userId} AND l.removed_at IS NULL AND l.source_book_id <> l.target_book_id
            ORDER BY l.confidence DESC NULLS LAST, l.created_at DESC, l.id DESC
            LIMIT #{limit}
            """)
    List<ProfileEchoEvidence> savedEchoes(
            @Param("userId") Long userId,
            @Param("limit") int limit);

    record FacetEvidenceRow(
            Long facetId,
            String evidenceType,
            Long sourceId,
            Long bookId,
            String label) {
    }

    @Select("""
            SELECT facet_id, evidence_type, source_id, book_id, label
            FROM profile_evidence
            WHERE user_id = #{userId}
            ORDER BY facet_id, id
            """)
    List<FacetEvidenceRow> facetEvidence(@Param("userId") Long userId);

    @Delete("""
            DELETE FROM profile_evidence
            WHERE user_id = #{userId} AND facet_id = #{facetId}
            """)
    int deleteFacetEvidence(
            @Param("userId") Long userId,
            @Param("facetId") Long facetId);

    @Insert("""
            INSERT INTO profile_evidence (
                user_id, facet_id, evidence_type, source_id, book_id, label
            ) VALUES (
                #{userId}, #{facetId}, #{type}, #{sourceId}, #{bookId}, #{label}
            )
            ON CONFLICT (facet_id, evidence_type, source_id) DO NOTHING
            """)
    int insertFacetEvidence(
            @Param("userId") Long userId,
            @Param("facetId") Long facetId,
            @Param("type") String type,
            @Param("sourceId") Long sourceId,
            @Param("bookId") Long bookId,
            @Param("label") String label);
}
