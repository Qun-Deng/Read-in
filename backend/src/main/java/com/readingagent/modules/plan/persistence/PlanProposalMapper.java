package com.readingagent.modules.plan.persistence;

import com.readingagent.modules.plan.model.PlanProposal;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
interface PlanProposalMapper {
    String SELECT_PROPOSAL = """
            SELECT id, request_id, dedup_key, kind, status, base_plan_id, base_plan_version,
                   input_json::text, draft_json::text, explanation, expires_at, confirmed_at, created_at
            FROM reading_plan_proposals
            WHERE user_id = #{userId}
            """;

    @Insert("""
            INSERT INTO reading_plan_proposals (
                user_id, request_id, dedup_key, kind, base_plan_id, base_plan_version,
                input_json, draft_json, explanation, expires_at
            )
            SELECT #{userId}, #{p.requestId}, #{p.dedupKey}, #{p.kind}, #{p.basePlanId},
                   #{p.basePlanVersion}, CAST(#{p.inputJson} AS jsonb), CAST(#{p.draftJson} AS jsonb),
                   #{p.explanation}, #{p.expiresAt}
            WHERE #{p.expiresAt} > statement_timestamp()
              AND (#{p.kind} = 'INITIAL' OR EXISTS (
                  SELECT 1 FROM reading_plans
                  WHERE user_id = #{userId} AND id = #{p.basePlanId}
                    AND version = #{p.basePlanVersion} AND status = 'ACTIVE'
              ))
            ON CONFLICT DO NOTHING
            """)
    int insertPending(@Param("userId") Long userId, @Param("p") PlanProposal.Pending proposal);

    @Select(SELECT_PROPOSAL + " AND id = #{id}")
    PlanProposal find(@Param("userId") Long userId, @Param("id") long id);

    @Select(SELECT_PROPOSAL + " AND request_id = #{requestId}")
    PlanProposal findByRequest(
            @Param("userId") Long userId, @Param("requestId") java.util.UUID requestId);

    @Select(SELECT_PROPOSAL + " AND dedup_key = #{dedupKey} AND status = 'PENDING'")
    PlanProposal findPendingByDedupKey(
            @Param("userId") Long userId, @Param("dedupKey") String dedupKey);

    // Compare the request, not a newly generated draft or a retry's expiry time.
    @Select(SELECT_PROPOSAL + """
              AND request_id = #{p.requestId} AND kind = #{p.kind}
              AND base_plan_id IS NOT DISTINCT FROM #{p.basePlanId}
              AND base_plan_version IS NOT DISTINCT FROM #{p.basePlanVersion}
              AND input_json = CAST(#{p.inputJson} AS jsonb)
            """)
    PlanProposal findMatchingRequest(@Param("userId") Long userId, @Param("p") PlanProposal.Pending proposal);

    @Update("""
            UPDATE reading_plan_proposals SET status = 'EXPIRED'
            WHERE user_id = #{userId} AND status = 'PENDING' AND expires_at <= statement_timestamp()
            """)
    int expireDue(@Param("userId") Long userId);

    @Update("""
            UPDATE reading_plan_proposals
            SET status = #{decision},
                confirmed_at = CASE WHEN #{decision} = 'CONFIRMED' THEN statement_timestamp() END
            WHERE user_id = #{userId} AND id = #{id} AND status = 'PENDING'
              AND expires_at > statement_timestamp() AND #{decision} IN ('CONFIRMED', 'REJECTED')
            """)
    int recordDecision(@Param("userId") Long userId, @Param("id") long id,
                       @Param("decision") PlanProposal.Status decision);
}
