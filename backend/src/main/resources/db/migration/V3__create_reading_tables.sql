ALTER TABLE books
    ADD CONSTRAINT uk_books_id_user UNIQUE (id, user_id);

CREATE TABLE reading_progress (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    book_id BIGINT NOT NULL,
    cfi VARCHAR(2048) NOT NULL,
    progress_percent NUMERIC(5, 2) NOT NULL,
    client_updated_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_reading_progress_user_book UNIQUE (user_id, book_id),
    CONSTRAINT fk_reading_progress_book_user
        FOREIGN KEY (book_id, user_id) REFERENCES books (id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_reading_progress_cfi CHECK (btrim(cfi) <> ''),
    CONSTRAINT ck_reading_progress_percent CHECK (progress_percent BETWEEN 0 AND 100)
);

CREATE TABLE reading_sessions (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    book_id BIGINT NOT NULL,
    client_session_id UUID NOT NULL,
    started_at TIMESTAMPTZ NOT NULL,
    read_date DATE NOT NULL,
    duration_seconds INTEGER NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_reading_sessions_user_client UNIQUE (user_id, client_session_id),
    CONSTRAINT fk_reading_sessions_book_user
        FOREIGN KEY (book_id, user_id) REFERENCES books (id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_reading_sessions_duration CHECK (duration_seconds BETWEEN 1 AND 7200)
);

CREATE INDEX idx_reading_sessions_user_date
    ON reading_sessions (user_id, read_date);

COMMENT ON TABLE reading_progress IS 'Latest EPUB reading position for each user and book';
COMMENT ON COLUMN reading_progress.cfi IS 'Opaque EPUB Canonical Fragment Identifier';
COMMENT ON COLUMN reading_progress.progress_percent IS 'Reading completion percentage from 0 to 100';
COMMENT ON COLUMN reading_progress.client_updated_at IS 'Client timestamp used for last-write-wins conflict resolution';
COMMENT ON COLUMN reading_progress.updated_at IS 'Server time when the winning progress update was stored';

COMMENT ON TABLE reading_sessions IS 'Append-only reading activity reported as incremental sessions';
COMMENT ON COLUMN reading_sessions.client_session_id IS 'Client-generated idempotency key for retry-safe reporting';
COMMENT ON COLUMN reading_sessions.started_at IS 'Session start instant including the client offset';
COMMENT ON COLUMN reading_sessions.read_date IS 'Local calendar date used for heatmap aggregation';
COMMENT ON COLUMN reading_sessions.duration_seconds IS 'Valid reading duration for this session';
