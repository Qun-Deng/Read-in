CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE parse_jobs (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    book_id BIGINT NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    total_chunks INTEGER NOT NULL DEFAULT 0,
    error_message TEXT,
    embedding_model VARCHAR(100),
    pipeline_version VARCHAR(50),
    attempt_count INTEGER NOT NULL DEFAULT 0,
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_parse_jobs_book UNIQUE (book_id),
    CONSTRAINT fk_parse_jobs_book_user
        FOREIGN KEY (book_id, user_id) REFERENCES books (id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_parse_jobs_status
        CHECK (status IN ('PENDING', 'PARSING', 'INDEXING', 'READY', 'FAILED')),
    CONSTRAINT ck_parse_jobs_total_chunks CHECK (total_chunks >= 0),
    CONSTRAINT ck_parse_jobs_attempt_count CHECK (attempt_count >= 0)
);

CREATE INDEX idx_parse_jobs_user_status
    ON parse_jobs (user_id, status, updated_at DESC);

CREATE TABLE book_chunks (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    book_id BIGINT NOT NULL,
    chunk_index INTEGER NOT NULL,
    chapter_title VARCHAR(255),
    anchor_json JSONB NOT NULL,
    content TEXT NOT NULL,
    embedding vector(1536) NOT NULL,
    embedding_model VARCHAR(100) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_book_chunks_book_index UNIQUE (book_id, chunk_index),
    CONSTRAINT fk_book_chunks_book_user
        FOREIGN KEY (book_id, user_id) REFERENCES books (id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_book_chunks_index CHECK (chunk_index >= 0),
    CONSTRAINT ck_book_chunks_content CHECK (btrim(content) <> '')
);

CREATE INDEX idx_book_chunks_user_book
    ON book_chunks (user_id, book_id);

COMMENT ON TABLE parse_jobs IS 'Latest asynchronous parse and embedding job for each book';
COMMENT ON COLUMN parse_jobs.status IS 'PENDING, PARSING, INDEXING, READY or FAILED';
COMMENT ON COLUMN parse_jobs.embedding_model IS 'Embedding model used for the latest completed index';
COMMENT ON COLUMN parse_jobs.pipeline_version IS 'Parser and indexing pipeline version';
COMMENT ON TABLE book_chunks IS 'Source-anchored EPUB chunks with fixed-dimension embeddings';
COMMENT ON COLUMN book_chunks.anchor_json IS 'Structured SourceAnchor metadata for reliable citations';
COMMENT ON COLUMN book_chunks.embedding_model IS 'Model that produced this embedding';
