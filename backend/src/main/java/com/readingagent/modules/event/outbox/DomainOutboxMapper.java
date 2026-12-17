package com.readingagent.modules.event.outbox;

import java.time.OffsetDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface DomainOutboxMapper {

    @Insert("""
            INSERT INTO domain_outbox (event_key, event_type, payload)
            VALUES (#{eventKey}, #{eventType}, CAST(#{payload} AS jsonb))
            """)
    int insert(
            @Param("eventKey") String eventKey,
            @Param("eventType") String eventType,
            @Param("payload") String payload);

    @Select(value="""
            WITH due AS (
                SELECT id FROM domain_outbox
                WHERE status='PENDING' AND next_attempt_at<=statement_timestamp()
                  AND (claim_until IS NULL OR claim_until<=statement_timestamp())
                ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED
            )
            UPDATE domain_outbox o SET claim_id=gen_random_uuid(),claim_until=clock_timestamp()+interval '1 minute'
            FROM due WHERE o.id=due.id
            RETURNING o.id, o.event_key AS eventKey, o.event_type AS eventType,
                      o.payload::text AS payload, o.attempts, o.claim_id::text AS claimId
            """,affectData=true)
    DomainOutboxEvent claimNext();

    @Update("""
            UPDATE domain_outbox
            SET status = 'PUBLISHED', published_at = #{publishedAt}, last_error = NULL,
                claim_id=NULL,claim_until=NULL
            WHERE id = #{id} AND status = 'PENDING' AND claim_id=CAST(#{claim} AS uuid)
            """)
    int markPublished(
            @Param("id") Long id,
            @Param("claim") String claim,
            @Param("publishedAt") OffsetDateTime publishedAt);

    @Update("""
            UPDATE domain_outbox
            SET attempts = attempts + 1,
                status=CASE WHEN attempts+1>=#{maxAttempts} THEN 'DEAD' ELSE 'PENDING' END,
                claim_id=NULL,claim_until=NULL,
                last_error = #{lastError},
                next_attempt_at = #{nextAttemptAt}
            WHERE id = #{id} AND status = 'PENDING' AND claim_id=CAST(#{claim} AS uuid)
            """)
    int markFailed(
            @Param("id") Long id,
            @Param("claim") String claim,
            @Param("maxAttempts") int maxAttempts,
            @Param("lastError") String lastError,
            @Param("nextAttemptAt") OffsetDateTime nextAttemptAt);
}
