CREATE TABLE domain_outbox (
    id BIGSERIAL PRIMARY KEY,
    event_key VARCHAR(80) NOT NULL,
    event_type VARCHAR(40) NOT NULL,
    payload JSONB NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_error VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMPTZ,
    CONSTRAINT uk_domain_outbox_event_key UNIQUE (event_key),
    CONSTRAINT ck_domain_outbox_status CHECK (status IN ('PENDING', 'PUBLISHED')),
    CONSTRAINT ck_domain_outbox_attempts CHECK (attempts >= 0)
);

CREATE INDEX idx_domain_outbox_pending_due
    ON domain_outbox (next_attempt_at, id)
    WHERE status = 'PENDING';

CREATE TABLE domain_event_consumptions (
    consumer_name VARCHAR(80) NOT NULL,
    event_key VARCHAR(80) NOT NULL,
    consumed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (consumer_name, event_key)
);

COMMENT ON TABLE domain_outbox IS 'Transactional outbox for internal domain events';
COMMENT ON TABLE domain_event_consumptions IS 'Consumer idempotency markers for delivered domain events';
