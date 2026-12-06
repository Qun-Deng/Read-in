package com.readingagent.modules.profile.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.readingagent.modules.profile.model.entity.ProfileFacet;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ProfileFacetMapper extends BaseMapper<ProfileFacet> {

    @Select("""
            INSERT INTO profile_facets (
                user_id, facet_type, facet_value, normalized_value, stance, origin, status
            ) VALUES (
                #{userId}, #{type}, #{value}, #{normalizedValue}, #{stance}, 'EXPLICIT', 'ACTIVE'
            )
            ON CONFLICT (user_id, origin, facet_type, normalized_value, stance) DO NOTHING
            RETURNING id
            """)
    Long insertExplicitIdempotent(
            @Param("userId") Long userId,
            @Param("type") String type,
            @Param("value") String value,
            @Param("normalizedValue") String normalizedValue,
            @Param("stance") String stance);

    @Select("""
            SELECT id, user_id, facet_type, facet_value, normalized_value, stance, origin,
                   confidence, statement, status, last_observed_at, created_at, updated_at
            FROM profile_facets
            WHERE user_id = #{userId} AND origin = 'EXPLICIT' AND status = 'ACTIVE'
            ORDER BY updated_at DESC, id DESC
            """)
    List<ProfileFacet> listExplicit(@Param("userId") Long userId);

    @Select("""
            SELECT id, user_id, facet_type, facet_value, normalized_value, stance, origin,
                   confidence, statement, status, last_observed_at, created_at, updated_at
            FROM profile_facets
            WHERE user_id = #{userId} AND origin = 'INFERRED' AND status = 'ACTIVE'
            ORDER BY confidence DESC, updated_at DESC, id DESC
            """)
    List<ProfileFacet> listInferred(@Param("userId") Long userId);

    @Select("""
            SELECT id, user_id, facet_type, facet_value, normalized_value, stance, origin,
                   confidence, statement, status, last_observed_at, created_at, updated_at
            FROM profile_facets
            WHERE user_id = #{userId} AND id = #{facetId} AND origin = 'EXPLICIT'
            """)
    ProfileFacet findExplicit(
            @Param("userId") Long userId,
            @Param("facetId") Long facetId);

    @Select("""
            SELECT id, user_id, facet_type, facet_value, normalized_value, stance, origin,
                   confidence, statement, status, last_observed_at, created_at, updated_at
            FROM profile_facets
            WHERE user_id = #{userId} AND origin = 'EXPLICIT'
              AND facet_type = #{type} AND normalized_value = #{normalizedValue} AND stance = #{stance}
            """)
    ProfileFacet findExplicitIdentity(
            @Param("userId") Long userId,
            @Param("type") String type,
            @Param("normalizedValue") String normalizedValue,
            @Param("stance") String stance);

    @Select("""
            SELECT id, user_id, facet_type, facet_value, normalized_value, stance, origin,
                   confidence, statement, status, last_observed_at, created_at, updated_at
            FROM profile_facets
            WHERE user_id = #{userId} AND origin = 'EXPLICIT'
            ORDER BY updated_at DESC, id DESC
            """)
    List<ProfileFacet> listExplicitAll(@Param("userId") Long userId);

    @Select("""
            SELECT COUNT(*)
            FROM profile_facets
            WHERE user_id = #{userId} AND origin = 'EXPLICIT' AND status = 'ACTIVE'
            """)
    long countExplicit(@Param("userId") Long userId);

    @Update("""
            UPDATE profile_facets
            SET facet_type = #{type}, facet_value = #{value}, normalized_value = #{normalizedValue},
                stance = #{stance}, updated_at = CURRENT_TIMESTAMP
            WHERE user_id = #{userId} AND id = #{facetId} AND origin = 'EXPLICIT'
              AND status = 'ACTIVE'
            """)
    int updateExplicit(
            @Param("userId") Long userId,
            @Param("facetId") Long facetId,
            @Param("type") String type,
            @Param("value") String value,
            @Param("normalizedValue") String normalizedValue,
            @Param("stance") String stance);

    @Delete("""
            DELETE FROM profile_facets
            WHERE user_id = #{userId} AND id = #{facetId} AND origin = 'EXPLICIT'
            """)
    int deleteExplicit(
            @Param("userId") Long userId,
            @Param("facetId") Long facetId);

    @Update("""
            UPDATE profile_facets
            SET status = 'RETIRED', updated_at = CURRENT_TIMESTAMP
            WHERE user_id = #{userId} AND origin = 'INFERRED' AND status = 'ACTIVE'
            """)
    int retireInferred(@Param("userId") Long userId);

    @Select("""
            INSERT INTO profile_facets (
                user_id, facet_type, facet_value, normalized_value, stance, origin,
                confidence, statement, status, last_observed_at
            ) VALUES (
                #{userId}, #{type}, #{value}, #{normalizedValue}, #{stance}, 'INFERRED',
                #{confidence}, #{statement}, 'ACTIVE', CURRENT_TIMESTAMP
            )
            ON CONFLICT (user_id, origin, facet_type, normalized_value, stance) DO UPDATE
            SET facet_value = excluded.facet_value,
                confidence = excluded.confidence,
                statement = excluded.statement,
                status = 'ACTIVE',
                last_observed_at = CURRENT_TIMESTAMP,
                updated_at = CURRENT_TIMESTAMP
            RETURNING id
            """)
    Long upsertInferred(
            @Param("userId") Long userId,
            @Param("type") String type,
            @Param("value") String value,
            @Param("normalizedValue") String normalizedValue,
            @Param("stance") String stance,
            @Param("confidence") java.math.BigDecimal confidence,
            @Param("statement") String statement);
}
