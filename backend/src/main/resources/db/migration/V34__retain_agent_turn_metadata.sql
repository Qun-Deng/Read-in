ALTER TABLE chat_messages
    ADD COLUMN agent_usage JSONB,
    ADD COLUMN agent_clarification JSONB;

COMMENT ON COLUMN chat_messages.agent_usage IS 'Foreground usage at SSE completion, excluding asynchronous jobs';
COMMENT ON COLUMN chat_messages.agent_clarification IS 'Server-side ordered book references for the next comparison reply';

-- Restore older turns only when the ledger has attributable foreground data.
-- No ledger rows is not proof of a free answer.
WITH snapshots AS (
    SELECT r.user_id, r.session_id, r.request_id,
           jsonb_build_object(
               'runId', r.id,
               'durationMs', r.duration_ms,
               'model', (array_agg(e.model ORDER BY (e.phase = 'ANSWER') DESC, e.id DESC))[1],
               'promptTokens', CASE WHEN count(e.prompt_tokens) = count(*) THEN sum(e.prompt_tokens) END,
               'completionTokens', CASE WHEN count(e.completion_tokens) = count(*) THEN sum(e.completion_tokens) END,
               'totalTokens', CASE WHEN count(e.total_tokens) = count(*) THEN sum(e.total_tokens) END,
               'costUsd', CASE WHEN count(e.cost_usd) = count(*) THEN sum(e.cost_usd) END,
               'fallbackUsed', bool_or(e.fallback_used)
           ) AS usage
    FROM agent_runs r JOIN ai_usage_events e ON e.run_id = r.id AND e.user_id = r.user_id
    WHERE r.agent_name = 'READING_AGENT' AND r.status = 'COMPLETED' AND e.status = 'SUCCESS'
      AND e.phase NOT IN ('DIGEST', 'TITLE', 'MEMORY', 'GRAPH', 'PROFILE', 'ECHO')
    GROUP BY r.id
)
UPDATE chat_messages m SET agent_usage = s.usage
FROM snapshots s
WHERE m.user_id = s.user_id AND m.session_id = s.session_id AND m.request_id = s.request_id
  AND m.role = 'ASSISTANT' AND m.status = 'COMPLETED';
