ALTER TABLE chat_sessions
    ADD COLUMN rolling_summary TEXT,
    ADD COLUMN summary_through_message_id BIGINT,
    ADD CONSTRAINT ck_chat_sessions_summary_length
        CHECK (rolling_summary IS NULL OR char_length(rolling_summary) <= 4000);

COMMENT ON COLUMN chat_sessions.rolling_summary IS
    'Compressed working-memory summary of older messages that rolled out of the recent history window';
COMMENT ON COLUMN chat_sessions.summary_through_message_id IS
    'Highest chat_messages.id already folded into rolling_summary';

CREATE TABLE reader_memories (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    memory_type VARCHAR(24) NOT NULL,
    content TEXT NOT NULL,
    source_session_id BIGINT,
    book_ids BIGINT[] NOT NULL DEFAULT '{}',
    embedding vector(1536),
    salience NUMERIC(4, 3) NOT NULL DEFAULT 0.700,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    last_accessed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_reader_memories_session
        FOREIGN KEY (source_session_id, user_id) REFERENCES chat_sessions (id, user_id)
        ON DELETE SET NULL (source_session_id),
    CONSTRAINT ck_reader_memories_type
        CHECK (memory_type IN ('INSIGHT', 'QUESTION', 'CROSS_BOOK_LINK', 'PREFERENCE_HINT')),
    CONSTRAINT ck_reader_memories_content
        CHECK (btrim(content) <> '' AND char_length(content) <= 1000),
    CONSTRAINT ck_reader_memories_salience
        CHECK (salience >= 0 AND salience <= 1),
    CONSTRAINT ck_reader_memories_status
        CHECK (status IN ('ACTIVE', 'FORGOTTEN'))
);

CREATE INDEX idx_reader_memories_user_active
    ON reader_memories (user_id, status, updated_at DESC, id DESC);

CREATE INDEX idx_reader_memories_content_trgm
    ON reader_memories USING gin (content gin_trgm_ops);

CREATE INDEX idx_reader_memories_embedding_hnsw
    ON reader_memories USING hnsw (embedding vector_cosine_ops);

COMMENT ON TABLE reader_memories IS
    'User-owned episodic reading memories distilled from assistant conversations, recalled with time decay';
