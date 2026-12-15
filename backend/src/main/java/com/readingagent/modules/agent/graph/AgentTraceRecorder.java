package com.readingagent.modules.agent.graph;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Persists StateGraph runs and node steps into agent_runs / agent_run_steps for observability. */
@Service
public class AgentTraceRecorder {
    private static final Logger log = LoggerFactory.getLogger(AgentTraceRecorder.class);

    private final JdbcTemplate jdbc;

    public AgentTraceRecorder(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Long startRun(long userId, Long sessionId, UUID requestId, String agentName, String mode) {
        try {
            return jdbc.queryForObject("""
                    INSERT INTO agent_runs (user_id, session_id, request_id, agent_name, mode, status)
                    VALUES (?, ?, ?, ?, ?, 'RUNNING')
                    RETURNING id
                    """, Long.class,
                    userId,
                    sessionId,
                    requestId,
                    truncate(agentName, 32, "ASSISTANT"),
                    truncate(mode, 32, "FACT_QA"));
        } catch (RuntimeException exception) {
            log.warn("Unable to start agent trace requestId={} sessionId={} cause={}", requestId, sessionId, exception.getClass().getSimpleName());
            return null;
        }
    }

    public void recordStep(Long runId, long userId, StepTrace step) {
        if (runId == null || step == null) {
            return;
        }
        try {
            jdbc.update("""
                    INSERT INTO agent_run_steps (run_id, user_id, step_index, node_name, summary, duration_ms)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """,
                    runId,
                    userId,
                    Math.max(0, step.stepIndex()),
                    truncate(step.nodeName(), 64, "step"),
                    truncate(step.summary(), 500, step.nodeName()),
                    (int) Math.min(Integer.MAX_VALUE, Math.max(0L, step.durationMs())));
        } catch (RuntimeException exception) {
            log.warn("Unable to record agent step runId={} stepIndex={} cause={}", runId, step.stepIndex(), exception.getClass().getSimpleName());
        }
    }

    public void finishRun(
            Long runId,
            long userId,
            String mode,
            String status,
            int toolCalls,
            int reflectionRounds,
            int evidenceCount,
            long durationMs,
            String errorMessage) {
        if (runId == null) {
            return;
        }
        try {
            jdbc.update("""
                    UPDATE agent_runs
                    SET mode = ?,
                        status = ?,
                        tool_calls = ?,
                        reflection_rounds = ?,
                        evidence_count = ?,
                        duration_ms = ?,
                        error_message = ?,
                        finished_at = CURRENT_TIMESTAMP
                    WHERE id = ? AND user_id = ? AND status = 'RUNNING'
                    """,
                    truncate(mode, 32, "FACT_QA"),
                    status,
                    Math.max(0, toolCalls),
                    Math.max(0, reflectionRounds),
                    Math.max(0, evidenceCount),
                    (int) Math.min(Integer.MAX_VALUE, Math.max(0L, durationMs)),
                    errorMessage == null ? null : truncate(errorMessage, 500, null),
                    runId,
                    userId);
        } catch (RuntimeException exception) {
            log.warn("Unable to finish agent trace run {}: {}", runId, exception.getClass().getSimpleName());
        }
    }

    private static String truncate(String value, int maxLength, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String trimmed = value.strip();
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }
}
