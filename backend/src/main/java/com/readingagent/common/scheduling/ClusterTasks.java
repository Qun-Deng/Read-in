package com.readingagent.common.scheduling;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Suppresses overlapping scans, not a substitute for idempotency of individual effects. */
@Component
public class ClusterTasks {
    private final JdbcTemplate db;
    private final Set<UUID> running=ConcurrentHashMap.newKeySet();

    public ClusterTasks(JdbcTemplate db) { this.db=db; }

    public void exclusive(String name,Runnable action) {
        UUID owner=UUID.randomUUID();
        if (db.update("""
                INSERT INTO scheduler_leases(task_name,owner,lease_until)
                VALUES(?,?,clock_timestamp()+interval '2 minutes')
                ON CONFLICT(task_name) DO UPDATE SET owner=excluded.owner,lease_until=excluded.lease_until
                WHERE scheduler_leases.lease_until<=clock_timestamp()
                """,name,owner)==0) return;
        running.add(owner);
        try { action.run(); }
        finally {
            running.remove(owner);
            db.update("DELETE FROM scheduler_leases WHERE task_name=? AND owner=?",name,owner);
        }
    }

    @Scheduled(fixedDelay=20000,scheduler="leaseScheduler")
    public void heartbeat() {
        if (!running.isEmpty()) db.update("""
                UPDATE scheduler_leases SET lease_until=clock_timestamp()+interval '2 minutes'
                WHERE owner=ANY(?) AND lease_until>clock_timestamp()
                """,(Object)running.toArray(UUID[]::new));
    }
}
