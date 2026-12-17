package com.readingagent.common.security;

import com.readingagent.common.exception.BusinessException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Shared sliding window. Closing a stream frees concurrency, not its request count. */
@Component
@ConditionalOnProperty(name="ai.rate-limit.shared",havingValue="true")
public class SharedAdmission {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Set<UUID> local = ConcurrentHashMap.newKeySet();

    public SharedAdmission(JdbcTemplate db, PlatformTransactionManager manager) {
        this.db=db;
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.setTimeout(5);
    }

    public AiRateLimiter.StreamPermit admit(long user,int rpm,int streams,boolean streaming) {
        UUID id=UUID.randomUUID();
        tx.executeWithoutResult(status->{
            db.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?, 13002))",Object.class,Long.toString(user));
            var usage=db.queryForMap("""
                    SELECT count(*) FILTER(WHERE admitted_at>statement_timestamp()-interval '60 seconds') AS rpm,
                           count(*) FILTER(WHERE active_until>statement_timestamp()) AS streams
                    FROM ai_admissions WHERE user_id=?
                    """,user);
            if (streaming && ((Number)usage.get("streams")).longValue()>=streams)
                throw new BusinessException(429,"当前进行中的 AI 对话过多，请稍候再试");
            if (((Number)usage.get("rpm")).longValue()>=rpm)
                throw new BusinessException(429,"AI 请求过于频繁，请稍后再试");
            db.update("""
                    INSERT INTO ai_admissions(permit_id,user_id,active_until)
                    VALUES (?,?,CASE WHEN ? THEN clock_timestamp()+interval '90 seconds' END)
                    """,id,user,streaming);
        });
        if (!streaming) return AiRateLimiter.StreamPermit.noop();
        local.add(id);
        return ()->{
            if (!local.remove(id)) return;
            try {
                db.update("UPDATE ai_admissions SET active_until=NULL WHERE permit_id=?",id);
            } catch (RuntimeException error) {
                LoggerFactory.getLogger(SharedAdmission.class).warn("Permit release deferred to expiry: {}",id);
            }
        };
    }

    @Scheduled(fixedDelay=15000,scheduler="leaseScheduler")
    public void renew() {
        if (!local.isEmpty()) db.update("""
                UPDATE ai_admissions SET active_until=clock_timestamp()+interval '90 seconds'
                WHERE permit_id=ANY(?) AND active_until>clock_timestamp()
                """,(Object)local.toArray(UUID[]::new));
    }

    @Scheduled(fixedDelay=60000,initialDelay=60000)
    public void prune() {
        db.update("""
                DELETE FROM ai_admissions WHERE permit_id IN (
                  SELECT permit_id FROM ai_admissions WHERE admitted_at<=statement_timestamp()-interval '60 seconds'
                    AND (active_until IS NULL OR active_until<=statement_timestamp())
                  ORDER BY admitted_at LIMIT 2000 FOR UPDATE SKIP LOCKED)
                """);
    }
}
