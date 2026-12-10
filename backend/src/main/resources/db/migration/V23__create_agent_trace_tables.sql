CREATE TABLE agent_runs (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    session_id BIGINT,
    request_id UUID,
    agent_name VARCHAR(32) NOT NULL DEFAULT 'ASSISTANT',
    mode VARCHAR(32) NOT NULL DEFAULT 'FACT_QA',
    status VARCHAR(16) NOT NULL DEFAULT 'RUNNING',
    tool_calls INTEGER NOT NULL DEFAULT 0,
    reflection_rounds INTEGER NOT NULL DEFAULT 0,
    evidence_count INTEGER NOT NULL DEFAULT 0,
    duration_ms INTEGER NOT NULL DEFAULT 0,
    error_message VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at TIMESTAMPTZ,
    CONSTRAINT uk_agent_runs_id_user UNIQUE (id, user_id),
    CONSTRAINT fk_agent_runs_session
        FOREIGN KEY (session_id, user_id) REFERENCES chat_sessions (id, user_id)
        ON DELETE SET NULL (session_id),
    CONSTRAINT ck_agent_runs_status
        CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED', 'CANCELLED')),
    CONSTRAINT ck_agent_runs_counts
        CHECK (tool_calls >= 0 AND reflection_rounds >= 0 AND evidence_count >= 0 AND duration_ms >= 0)
);

CREATE INDEX idx_agent_runs_user_created
    ON agent_runs (user_id, created_at DESC, id DESC);

CREATE INDEX idx_agent_runs_user_session
    ON agent_runs (user_id, session_id, created_at DESC);

CREATE TABLE agent_run_steps (
    id BIGSERIAL PRIMARY KEY,
    run_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    step_index INTEGER NOT NULL,
    node_name VARCHAR(64) NOT NULL,
    summary VARCHAR(500) NOT NULL,
    duration_ms INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_agent_run_steps_run
        FOREIGN KEY (run_id, user_id) REFERENCES agent_runs (id, user_id) ON DELETE CASCADE,
    CONSTRAINT uk_agent_run_steps_order UNIQUE (run_id, step_index),
    CONSTRAINT ck_agent_run_steps_index CHECK (step_index >= 0 AND duration_ms >= 0)
);

CREATE INDEX idx_agent_run_steps_run_order
    ON agent_run_steps (run_id, step_index ASC);

COMMENT ON TABLE agent_runs IS 'Execution audit trail for StateGraph-orchestrated agent runs';
COMMENT ON TABLE agent_run_steps IS 'Per-node step trace within an agent run for observability and evaluation';
