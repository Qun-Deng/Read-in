package com.readingagent.modules.readingagent.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Settle abandoned turns from persisted facts. Never repeat model calls or business actions. */
@Service
public class AgentTurnRecovery {
    private static final Logger log = LoggerFactory.getLogger(AgentTurnRecovery.class);
    private final JdbcTemplate jdbc;
    private final long staleMs;

    public AgentTurnRecovery(JdbcTemplate jdbc, @Value("${chat.stream.timeout-ms:90000}") long timeoutMs) {
        this.jdbc = jdbc;
        // Allow a full extra stream timeout for in-flight callbacks and transaction commits.
        this.staleMs = Math.max(300_000L, 2 * timeoutMs);
    }

    @Scheduled(fixedDelayString = "${readingagent.recovery.interval-ms:60000}",
            initialDelayString = "${readingagent.recovery.initial-delay-ms:15000}")
    @Transactional
    public void reconcile() {
        // The user-message fingerprint also identifies the interval between startTurn and startRun.
        // chat_messages is shared with other features, so age alone is never sufficient.
        int messages = jdbc.update("""
                WITH stale AS (
                    SELECT a.id FROM chat_messages a
                    JOIN chat_messages q ON q.user_id = a.user_id AND q.request_id = a.request_id
                        AND q.session_id = a.session_id AND q.role = 'USER'
                    WHERE a.role = 'ASSISTANT' AND a.status = 'PENDING'
                        AND ((a.agent_owner IS NULL AND a.updated_at < now() - ? * interval '1 millisecond')
                            OR a.agent_lease_until<=clock_timestamp())
                        AND (q.agent_request_hash IS NOT NULL OR EXISTS (
                            SELECT FROM agent_runs r WHERE r.user_id = a.user_id AND r.session_id = a.session_id
                                AND r.request_id = a.request_id AND r.agent_name = 'READING_AGENT'
                        ))
                    ORDER BY a.updated_at, a.id LIMIT 100 FOR UPDATE OF a SKIP LOCKED
                )
                UPDATE chat_messages a
                SET status = 'FAILED', error_message = CASE WHEN agent_cancel_requested THEN 'Client disconnected'
                    ELSE 'Agent turn expired' END, updated_at = now()
                FROM stale WHERE a.id = stale.id AND a.status = 'PENDING'
                """, staleMs);

        // A process can exit after committing the answer but before recording the final trace.
        // Deleted sessions leave a trace with no answer. Do not attach it to a later session.
        int runs = jdbc.update("""
                WITH stale AS (
                    SELECT r.id, a.status AS answer_status, a.error_message AS reason,
                           COALESCE(a.updated_at, now()) AS ended
                    FROM agent_runs r LEFT JOIN chat_messages a
                      ON a.user_id = r.user_id AND a.request_id = r.request_id
                      AND a.session_id = r.session_id AND a.role = 'ASSISTANT'
                    WHERE r.agent_name = 'READING_AGENT' AND r.status = 'RUNNING'
                      AND r.created_at < now() - ? * interval '1 millisecond'
                      AND a.status IS DISTINCT FROM 'PENDING'
                    ORDER BY r.created_at, r.id LIMIT 100 FOR UPDATE OF r SKIP LOCKED
                )
                UPDATE agent_runs r SET
                    status = CASE WHEN stale.answer_status = 'COMPLETED' THEN 'COMPLETED'
                                  WHEN stale.reason = 'Client disconnected' THEN 'CANCELLED' ELSE 'FAILED' END,
                    finished_at = GREATEST(stale.ended, r.created_at),
                    duration_ms = LEAST(2147483647, GREATEST(0, EXTRACT(EPOCH FROM (stale.ended-r.created_at))*1000))::int,
                    error_message = CASE WHEN stale.answer_status = 'COMPLETED' THEN NULL
                                         ELSE COALESCE(stale.reason, 'Agent answer unavailable') END
                FROM stale WHERE stale.id = r.id AND r.status = 'RUNNING'
                """, staleMs);
        if (messages + runs > 0) log.info("Reconciled {} abandoned answers and {} traces", messages, runs);
    }
}
