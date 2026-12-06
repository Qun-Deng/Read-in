CREATE TABLE reading_reviews (
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    start_date DATE NOT NULL,
    end_date DATE NOT NULL,
    input_hash BYTEA NOT NULL,
    generation_id UUID NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    reflection TEXT,
    PRIMARY KEY (user_id, start_date, end_date)
);
