CREATE TABLE reading_plan_proposals (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    request_id UUID NOT NULL,
    dedup_key VARCHAR(128),
    kind VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    base_plan_id BIGINT,
    base_plan_version BIGINT,
    input_json JSONB NOT NULL,
    draft_json JSONB NOT NULL,
    explanation TEXT,
    expires_at TIMESTAMPTZ NOT NULL,
    confirmed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp(),
    -- Only a confirmed proposal can be the target of a plan's source foreign key.
    confirmed_id BIGINT GENERATED ALWAYS AS (CASE WHEN status = 'CONFIRMED' THEN id END) STORED,
    CONSTRAINT uk_plan_proposals_confirmed_user UNIQUE (confirmed_id, user_id),
    CONSTRAINT uk_plan_proposals_request UNIQUE (user_id, request_id),
    CONSTRAINT ck_plan_proposals_dedup CHECK (dedup_key IS NULL OR btrim(dedup_key) <> ''),
    CONSTRAINT ck_plan_proposals_base CHECK (
        (kind = 'INITIAL' AND base_plan_id IS NULL AND base_plan_version IS NULL)
        OR (kind = 'REPLAN' AND base_plan_id IS NOT NULL AND base_plan_version IS NOT NULL)
    ),
    CONSTRAINT ck_plan_proposals_status CHECK (status IN ('PENDING', 'CONFIRMED', 'REJECTED', 'EXPIRED')),
    CONSTRAINT ck_plan_proposals_json CHECK (
        jsonb_typeof(input_json) = 'object' AND jsonb_typeof(draft_json) = 'object'
    ),
    CONSTRAINT ck_plan_proposals_expiry CHECK (expires_at > created_at),
    CONSTRAINT ck_plan_proposals_confirmation CHECK (
        (status = 'CONFIRMED' AND confirmed_at IS NOT NULL
            AND confirmed_at >= created_at AND confirmed_at < expires_at)
        OR (status <> 'CONFIRMED' AND confirmed_at IS NULL)
    )
);

CREATE UNIQUE INDEX uk_plan_proposals_pending_key
    ON reading_plan_proposals (user_id, dedup_key)
    WHERE status = 'PENDING' AND dedup_key IS NOT NULL;
CREATE INDEX idx_plan_proposals_pending_expiry
    ON reading_plan_proposals (user_id, expires_at) WHERE status = 'PENDING';

CREATE TABLE reading_plans (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    version BIGINT NOT NULL CHECK (version > 0),
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUPERSEDED')),
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    daily_minutes INTEGER NOT NULL CHECK (daily_minutes BETWEEN 10 AND 120),
    source_proposal_id BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp(),
    CONSTRAINT uk_reading_plans_id_user UNIQUE (id, user_id),
    CONSTRAINT uk_reading_plans_version UNIQUE (user_id, version),
    CONSTRAINT uk_reading_plans_base UNIQUE (id, user_id, version),
    CONSTRAINT uk_reading_plans_source UNIQUE (user_id, source_proposal_id),
    CONSTRAINT fk_reading_plans_source FOREIGN KEY (source_proposal_id, user_id)
        REFERENCES reading_plan_proposals (confirmed_id, user_id),
    CONSTRAINT ck_reading_plans_duration CHECK (end_date - start_date BETWEEN 6 AND 29)
);

CREATE UNIQUE INDEX uk_reading_plans_active ON reading_plans (user_id) WHERE status = 'ACTIVE';

ALTER TABLE reading_plan_proposals ADD CONSTRAINT fk_plan_proposals_base
    FOREIGN KEY (base_plan_id, user_id, base_plan_version)
    REFERENCES reading_plans (id, user_id, version);

CREATE TABLE reading_plan_items (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    plan_id BIGINT NOT NULL,
    book_id BIGINT,
    scheduled_date DATE NOT NULL,
    start_spine_index INTEGER NOT NULL,
    start_chunk_index INTEGER NOT NULL,
    end_spine_index INTEGER NOT NULL,
    end_chunk_index INTEGER NOT NULL,
    planned_minutes INTEGER NOT NULL CHECK (planned_minutes BETWEEN 1 AND 120),
    position INTEGER NOT NULL CHECK (position BETWEEN 1 AND 2),
    status VARCHAR(16) NOT NULL DEFAULT 'PLANNED' CHECK (status IN ('PLANNED', 'COMPLETED', 'SKIPPED')),
    CONSTRAINT fk_plan_items_plan FOREIGN KEY (plan_id, user_id)
        REFERENCES reading_plans (id, user_id) ON DELETE CASCADE,
    CONSTRAINT fk_plan_items_book FOREIGN KEY (book_id, user_id)
        REFERENCES books (id, user_id) ON DELETE SET NULL (book_id),
    CONSTRAINT uk_plan_items_slot UNIQUE (plan_id, scheduled_date, position),
    CONSTRAINT ck_plan_items_spines CHECK (start_spine_index > 0 AND end_spine_index >= start_spine_index),
    CONSTRAINT ck_plan_items_chunks CHECK (
        start_chunk_index >= 0 AND end_chunk_index >= start_chunk_index
        AND (start_spine_index = end_spine_index OR start_chunk_index < end_chunk_index)
    )
);

CREATE INDEX idx_plan_items_user_book ON reading_plan_items (user_id, book_id);

COMMENT ON COLUMN reading_plan_proposals.dedup_key IS 'Optional key shared by equivalent pending evaluations';
COMMENT ON COLUMN reading_plan_proposals.draft_json IS 'Structured proposal only, never the model prompt';
COMMENT ON COLUMN reading_plan_items.book_id IS 'Cleared on book deletion to preserve historical time allocations';
COMMENT ON COLUMN reading_plan_items.start_chunk_index IS 'Inclusive, zero-based index across the entire book';
