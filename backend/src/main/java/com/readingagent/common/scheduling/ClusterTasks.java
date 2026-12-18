package com.readingagent.common.scheduling;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Suppresses overlapping scans, not a substitute for idempotency of individual effects. */
@Component
public class ClusterTasks {
    private final JdbcTemplate db;
    private final Set<UUID> running=ConcurrentHashMap.newKeySet();
    private record Lease(String name, UUID owner) {}
    private final ThreadLocal<Lease> current = new ThreadLocal<>();

    public ClusterTasks(JdbcTemplate db) { this.db=db; }

    public boolean exclusive(String name,Runnable action) {
        TaskCancellation.check();
        UUID owner=UUID.randomUUID();
        if (db.update("""
                INSERT INTO scheduler_leases(task_name,owner,lease_until)
                VALUES(?,?,clock_timestamp()+interval '2 minutes')
                ON CONFLICT(task_name) DO UPDATE SET owner=excluded.owner,lease_until=excluded.lease_until
                WHERE scheduler_leases.lease_until<=clock_timestamp()
                """,name,owner)==0) return false;
        Lease previous = current.get();
        current.set(new Lease(name, owner));
        running.add(owner);
        try {
            action.run();
            return true;
        }
        finally {
            if (previous == null) current.remove();
            else current.set(previous);
            running.remove(owner);
            db.update("DELETE FROM scheduler_leases WHERE task_name=? AND owner=?",name,owner);
        }
    }

    public void checkCurrent() {
        TaskCancellation.check();
        Lease lease = current.get();
        if (lease == null) return;
        // In a writer transaction the row stays fenced until the effects commit.
        if (db.queryForList("""
                SELECT owner FROM scheduler_leases
                WHERE task_name=? AND owner=? AND lease_until>clock_timestamp() FOR SHARE
                """, UUID.class, lease.name(), lease.owner()).isEmpty()) {
            throw new CancellationException("Background task lease expired");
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
