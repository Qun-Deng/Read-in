ALTER TABLE book_chunks
    ADD CONSTRAINT uk_book_chunks_id_user UNIQUE (id, user_id);

CREATE TABLE chat_sessions (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    book_id BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_chat_sessions_id_user UNIQUE (id, user_id),
    CONSTRAINT fk_chat_sessions_book_user
        FOREIGN KEY (book_id, user_id) REFERENCES books (id, user_id) ON DELETE CASCADE
);

CREATE INDEX idx_chat_sessions_user_book_updated
    ON chat_sessions (user_id, book_id, updated_at DESC, id DESC);

CREATE TABLE chat_messages (
    id BIGSERIAL PRIMARY KEY,
    session_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    request_id UUID NOT NULL,
    role VARCHAR(16) NOT NULL,
    content TEXT,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    error_message VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_chat_messages_id_user UNIQUE (id, user_id),
    CONSTRAINT uk_chat_messages_request_role UNIQUE (user_id, request_id, role),
    CONSTRAINT fk_chat_messages_session_user
        FOREIGN KEY (session_id, user_id) REFERENCES chat_sessions (id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_chat_messages_role CHECK (role IN ('USER', 'ASSISTANT')),
    CONSTRAINT ck_chat_messages_status CHECK (status IN ('PENDING', 'COMPLETED', 'FAILED')),
    CONSTRAINT ck_chat_messages_content CHECK (
        (role = 'USER' AND status = 'COMPLETED' AND content IS NOT NULL AND btrim(content) <> '')
        OR (
            role = 'ASSISTANT'
            AND (
                (status = 'PENDING' AND content IS NULL)
                OR (status = 'COMPLETED' AND content IS NOT NULL AND btrim(content) <> '')
                OR status = 'FAILED'
            )
        )
    ),
    CONSTRAINT ck_chat_messages_content_length
        CHECK (content IS NULL OR char_length(content) <= 100000),
    CONSTRAINT ck_chat_messages_error CHECK (status = 'FAILED' OR error_message IS NULL)
);

CREATE INDEX idx_chat_messages_user_session_created
    ON chat_messages (user_id, session_id, created_at ASC, id ASC);

CREATE TABLE chat_message_citations (
    id BIGSERIAL PRIMARY KEY,
    message_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    chunk_id BIGINT NOT NULL,
    citation_label VARCHAR(16) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_chat_citations_message_label UNIQUE (message_id, citation_label),
    CONSTRAINT fk_chat_citations_message_user
        FOREIGN KEY (message_id, user_id) REFERENCES chat_messages (id, user_id) ON DELETE CASCADE,
    CONSTRAINT fk_chat_citations_chunk_user
        FOREIGN KEY (chunk_id, user_id) REFERENCES book_chunks (id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_chat_citations_label CHECK (citation_label ~ '^C[1-9][0-9]{0,3}$')
);

CREATE INDEX idx_chat_citations_user_message
    ON chat_message_citations (user_id, message_id);

COMMENT ON TABLE chat_sessions IS 'User-owned chat threads scoped to one book';
COMMENT ON TABLE chat_messages IS 'Ordered user questions and assistant answers keyed by client request';
COMMENT ON COLUMN chat_messages.request_id IS 'Client-generated idempotency key shared by the question and answer';
COMMENT ON TABLE chat_message_citations IS 'Validated chunk citations attached to assistant messages';
COMMENT ON COLUMN chat_message_citations.citation_label IS 'Model-facing marker such as C1';
