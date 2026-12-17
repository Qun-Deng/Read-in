CREATE TABLE ai_budget_reservations (
    call_id UUID PRIMARY KEY,
    user_id BIGINT REFERENCES users(id) ON DELETE CASCADE,
    run_id BIGINT,
    request_id UUID,
    model VARCHAR(128) NOT NULL,
    byok BOOLEAN NOT NULL,
    phase VARCHAR(32) NOT NULL,
    state VARCHAR(16) NOT NULL CHECK (state IN ('RESERVED','IN_FLIGHT','SETTLED','REVIEW','RELEASED')),
    reserved_tokens BIGINT NOT NULL CHECK (reserved_tokens >= 0),
    reserved_usd NUMERIC(20,8) NOT NULL CHECK (reserved_usd >= 0),
    charged_tokens BIGINT CHECK (charged_tokens >= 0),
    charged_usd NUMERIC(20,8) CHECK (charged_usd >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    expires_at TIMESTAMPTZ NOT NULL,
    settled_at TIMESTAMPTZ,
    reconciliation_ref VARCHAR(160),
    CHECK (state <> 'SETTLED' OR (charged_tokens IS NOT NULL AND charged_usd IS NOT NULL))
);
CREATE INDEX ai_budget_user_window ON ai_budget_reservations(user_id,created_at);
CREATE INDEX ai_budget_run ON ai_budget_reservations(run_id) WHERE run_id IS NOT NULL;
CREATE INDEX ai_budget_platform_window ON ai_budget_reservations(created_at) WHERE NOT byok;
CREATE INDEX ai_budget_expiry ON ai_budget_reservations(expires_at) WHERE state IN ('RESERVED','IN_FLIGHT');
ALTER TABLE ai_usage_events ADD COLUMN call_id UUID UNIQUE;

-- Old records and bypassed calls lack a reservation. A settled call counts only once.
CREATE VIEW ai_budget_spend AS
SELECT user_id, run_id, byok, created_at,
       coalesce(charged_tokens,reserved_tokens) AS tokens,
       coalesce(charged_usd,reserved_usd) AS usd
FROM ai_budget_reservations WHERE state <> 'RELEASED'
UNION ALL
SELECT user_id, run_id, byok, created_at, coalesce(total_tokens,0), coalesce(cost_usd,0)
FROM ai_usage_events WHERE call_id IS NULL AND status IN ('SUCCESS','CANCELLED','FAILED');
