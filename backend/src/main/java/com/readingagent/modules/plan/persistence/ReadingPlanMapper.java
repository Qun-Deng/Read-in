package com.readingagent.modules.plan.persistence;

import com.readingagent.modules.plan.model.ReadingPlan;
import com.readingagent.modules.plan.model.ReadingPlanItem;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
interface ReadingPlanMapper {
    String SELECT_PLAN = """
            SELECT id, version, status, start_date, end_date, daily_minutes,
                   source_proposal_id, created_at, updated_at
            FROM reading_plans WHERE user_id = #{userId}
            """;

    @Select(SELECT_PLAN + " AND status = 'ACTIVE'")
    ReadingPlan active(@Param("userId") Long userId);

    @Select(SELECT_PLAN + " AND id = #{id}")
    ReadingPlan find(@Param("userId") Long userId, @Param("id") long id);

    @Select(SELECT_PLAN + " AND source_proposal_id = #{proposalId}")
    ReadingPlan findByProposal(@Param("userId") Long userId, @Param("proposalId") long proposalId);

    @Select("""
            SELECT user_id FROM reading_plans
            WHERE status = 'ACTIVE'
              AND user_id > #{afterUserId}
            ORDER BY user_id
            LIMIT #{limit}
            """)
    List<Long> activeUserIds(
            @Param("afterUserId") long afterUserId,
            @Param("limit") int limit);

    @Update("""
            UPDATE reading_plans SET status = 'SUPERSEDED', updated_at = statement_timestamp()
            WHERE user_id = #{userId} AND id = #{id} AND version = #{version} AND status = 'ACTIVE'
            """)
    int supersede(@Param("userId") Long userId, @Param("id") long id, @Param("version") long version);

    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    @Select(value = """
            INSERT INTO reading_plans (user_id, version, start_date, end_date, daily_minutes, source_proposal_id)
            SELECT user_id, COALESCE(base_plan_version, 0) + 1, #{start}, #{end}, #{minutes}, id
            FROM reading_plan_proposals
            WHERE user_id = #{userId} AND id = #{proposalId} AND status = 'CONFIRMED'
            ON CONFLICT DO NOTHING
            RETURNING id
            """, affectData = true)
    Long insertVersion(@Param("userId") Long userId, @Param("proposalId") long proposalId,
                       @Param("start") LocalDate start, @Param("end") LocalDate end,
                       @Param("minutes") int minutes);

    @Insert("""
            <script>
            WITH slots (book_id, scheduled_date, start_spine, start_chunk, end_spine, end_chunk,
                        minutes, position) AS (VALUES
                <foreach collection="slots" item="s" separator=",">
                    (#{s.bookId}, #{s.scheduledDate}, #{s.startSpineIndex}, #{s.startChunkIndex},
                     #{s.endSpineIndex}, #{s.endChunkIndex}, #{s.plannedMinutes}, #{s.position})
                </foreach>
            )
            INSERT INTO reading_plan_items (
                user_id, plan_id, book_id, scheduled_date, start_spine_index, start_chunk_index,
                end_spine_index, end_chunk_index, planned_minutes, position
            )
            SELECT p.user_id, p.id, b.id, s.scheduled_date, s.start_spine, s.start_chunk,
                   s.end_spine, s.end_chunk, s.minutes, s.position
            FROM (SELECT *, sum(minutes) OVER (PARTITION BY scheduled_date) AS day_minutes FROM slots) s
            JOIN reading_plans p ON p.user_id = #{userId} AND p.id = #{planId} AND p.status = 'ACTIVE'
            JOIN books b ON b.user_id = p.user_id AND b.id = s.book_id
            WHERE s.scheduled_date BETWEEN p.start_date AND p.end_date AND s.day_minutes &lt;= p.daily_minutes
            </script>
            """)
    int insertItems(@Param("userId") Long userId, @Param("planId") long planId,
                    @Param("slots") List<ReadingPlanItem.Slot> slots);

    String SELECT_ITEMS_PROJECTION = """
            , book_spine_totals AS (
                SELECT bc.book_id,
                       COUNT(DISTINCT bc.anchor_json ->> 'spineIndex') AS total_spines
                FROM book_chunks bc
                WHERE bc.user_id = #{userId}
                  AND bc.book_id IN (SELECT DISTINCT book_id FROM plan_items WHERE book_id IS NOT NULL)
                GROUP BY bc.book_id
            ), title_spine_counts AS (
                SELECT bc.book_id, btrim(bc.chapter_title) AS normalized_title,
                       COUNT(DISTINCT bc.anchor_json ->> 'spineIndex') AS title_spines
                FROM book_chunks bc
                WHERE bc.user_id = #{userId}
                  AND bc.book_id IN (SELECT DISTINCT book_id FROM plan_items WHERE book_id IS NOT NULL)
                  AND bc.chapter_title IS NOT NULL
                  AND btrim(bc.chapter_title) <> ''
                GROUP BY bc.book_id, btrim(bc.chapter_title)
            )
            SELECT pi.id, pi.plan_id, pi.book_id, pi.scheduled_date, pi.start_spine_index,
                   pi.start_chunk_index, pi.end_spine_index, pi.end_chunk_index,
                   pi.planned_minutes, pi.position, pi.status, pi.book_title,
                   CASE
                       WHEN pi.raw_start_title IS NULL OR btrim(pi.raw_start_title) = ''
                            OR lower(btrim(pi.raw_start_title)) = 'unnamed chapter' THEN NULL
                       WHEN COALESCE(st.title_spines, 0) >= 3
                            AND COALESCE(st.title_spines, 0) * 2 >= COALESCE(bt.total_spines, 1) THEN NULL
                       ELSE btrim(pi.raw_start_title)
                   END AS start_chapter_title,
                   CASE
                       WHEN pi.raw_end_title IS NULL OR btrim(pi.raw_end_title) = ''
                            OR lower(btrim(pi.raw_end_title)) = 'unnamed chapter' THEN NULL
                       WHEN COALESCE(et.title_spines, 0) >= 3
                            AND COALESCE(et.title_spines, 0) * 2 >= COALESCE(bt.total_spines, 1) THEN NULL
                       ELSE btrim(pi.raw_end_title)
                   END AS end_chapter_title
            FROM plan_items pi
            LEFT JOIN book_spine_totals bt ON bt.book_id = pi.book_id
            LEFT JOIN title_spine_counts st
              ON st.book_id = pi.book_id AND st.normalized_title = btrim(pi.raw_start_title)
            LEFT JOIN title_spine_counts et
              ON et.book_id = pi.book_id AND et.normalized_title = btrim(pi.raw_end_title)
            """;

    @Select("""
            WITH plan_items AS (
                SELECT i.id, i.plan_id, i.book_id, i.scheduled_date, i.start_spine_index,
                       i.start_chunk_index, i.end_spine_index, i.end_chunk_index,
                       i.planned_minutes, i.position, i.status, b.title AS book_title,
                       sc.chapter_title AS raw_start_title,
                       ec.chapter_title AS raw_end_title
                FROM reading_plan_items i
                LEFT JOIN books b ON b.id = i.book_id AND b.user_id = i.user_id
                LEFT JOIN book_chunks sc
                  ON sc.user_id = i.user_id AND sc.book_id = i.book_id AND sc.chunk_index = i.start_chunk_index
                LEFT JOIN book_chunks ec
                  ON ec.user_id = i.user_id AND ec.book_id = i.book_id AND ec.chunk_index = i.end_chunk_index
                WHERE i.user_id = #{userId} AND i.plan_id = #{planId}
            )
            """ + SELECT_ITEMS_PROJECTION + " ORDER BY pi.scheduled_date, pi.position")
    List<ReadingPlanItem> items(@Param("userId") Long userId, @Param("planId") long planId);

    @Select("""
            WITH plan_items AS (
                SELECT i.id, i.plan_id, i.book_id, i.scheduled_date, i.start_spine_index,
                       i.start_chunk_index, i.end_spine_index, i.end_chunk_index,
                       i.planned_minutes, i.position, i.status, b.title AS book_title,
                       sc.chapter_title AS raw_start_title,
                       ec.chapter_title AS raw_end_title
                FROM reading_plan_items i
                LEFT JOIN books b ON b.id = i.book_id AND b.user_id = i.user_id
                LEFT JOIN book_chunks sc
                  ON sc.user_id = i.user_id AND sc.book_id = i.book_id AND sc.chunk_index = i.start_chunk_index
                LEFT JOIN book_chunks ec
                  ON ec.user_id = i.user_id AND ec.book_id = i.book_id AND ec.chunk_index = i.end_chunk_index
                WHERE i.user_id = #{userId} AND i.id = #{itemId}
            )
            """ + SELECT_ITEMS_PROJECTION)
    ReadingPlanItem findOwnedItem(
            @Param("userId") Long userId, @Param("itemId") long itemId);

    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    @Select(value = """
            UPDATE reading_plan_items i
            SET status = #{status}
            FROM reading_plans p
            WHERE i.user_id = #{userId} AND i.id = #{itemId}
              AND p.user_id = i.user_id AND p.id = i.plan_id AND p.status = 'ACTIVE'
            RETURNING i.id
            """, affectData = true)
    Long updateActiveStatus(
            @Param("userId") Long userId,
            @Param("itemId") long itemId,
            @Param("status") ReadingPlanItem.Status status);
}
