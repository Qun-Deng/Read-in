CREATE TABLE ai_usage_events (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT REFERENCES users (id) ON DELETE CASCADE,
    run_id BIGINT REFERENCES agent_runs (id) ON DELETE SET NULL,
    session_id BIGINT,
    request_id UUID,
    task_kind VARCHAR(48) NOT NULL DEFAULT 'GENERAL',
    phase VARCHAR(32) NOT NULL DEFAULT 'OTHER',
    call_type VARCHAR(16) NOT NULL,
    provider VARCHAR(64) NOT NULL,
    model VARCHAR(128) NOT NULL,
    byok BOOLEAN NOT NULL DEFAULT FALSE,
    fallback_used BOOLEAN NOT NULL DEFAULT FALSE,
    status VARCHAR(24) NOT NULL,
    usage_source VARCHAR(16) NOT NULL,
    prompt_tokens INTEGER,
    completion_tokens INTEGER,
    total_tokens INTEGER,
    cost_usd NUMERIC(14, 8),
    latency_ms INTEGER NOT NULL DEFAULT 0,
    first_token_ms INTEGER,
    error_code VARCHAR(64),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_ai_usage_call_type
        CHECK (call_type IN ('CHAT', 'CHAT_STREAM', 'EMBEDDING')),
    CONSTRAINT ck_ai_usage_status
        CHECK (status IN ('SUCCESS', 'FAILED', 'BUDGET_BLOCKED', 'CIRCUIT_OPEN', 'CANCELLED')),
    CONSTRAINT ck_ai_usage_source
        CHECK (usage_source IN ('ACTUAL', 'ESTIMATED', 'UNKNOWN')),
    CONSTRAINT ck_ai_usage_non_negative
        CHECK ((prompt_tokens IS NULL OR prompt_tokens >= 0)
            AND (completion_tokens IS NULL OR completion_tokens >= 0)
            AND (total_tokens IS NULL OR total_tokens >= 0)
            AND (cost_usd IS NULL OR cost_usd >= 0)
            AND latency_ms >= 0
            AND (first_token_ms IS NULL OR first_token_ms >= 0))
);

CREATE INDEX idx_ai_usage_user_created
    ON ai_usage_events (user_id, created_at DESC, id DESC);

CREATE INDEX idx_ai_usage_run
    ON ai_usage_events (run_id, created_at ASC)
    WHERE run_id IS NOT NULL;

CREATE INDEX idx_ai_usage_user_phase_created
    ON ai_usage_events (user_id, phase, created_at DESC);

COMMENT ON TABLE ai_usage_events IS 'Per-call AI Gateway usage, routing, latency, and cost ledger for chat, streaming, and embedding invocations';
