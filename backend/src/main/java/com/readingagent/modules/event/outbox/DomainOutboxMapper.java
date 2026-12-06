package com.readingagent.modules.event.outbox;

import java.time.OffsetDateTime;
import java.util.List;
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

    @Select("""
            SELECT id, event_key AS eventKey, event_type AS eventType,
                   payload::text AS payload, attempts
            FROM domain_outbox
            WHERE status = 'PENDING' AND next_attempt_at <= CURRENT_TIMESTAMP
            ORDER BY id
            LIMIT #{limit}
            FOR UPDATE SKIP LOCKED
            """)
    List<DomainOutboxEvent> findPendingDue(@Param("limit") int limit);

    @Update("""
            UPDATE domain_outbox
            SET status = 'PUBLISHED', published_at = #{publishedAt}, last_error = NULL
            WHERE id = #{id} AND status = 'PENDING'
            """)
    int markPublished(
            @Param("id") Long id,
            @Param("publishedAt") OffsetDateTime publishedAt);

    @Update("""
            UPDATE domain_outbox
            SET attempts = attempts + 1,
                last_error = #{lastError},
                next_attempt_at = #{nextAttemptAt}
            WHERE id = #{id} AND status = 'PENDING'
            """)
    int markFailed(
            @Param("id") Long id,
            @Param("lastError") String lastError,
            @Param("nextAttemptAt") OffsetDateTime nextAttemptAt);
}
