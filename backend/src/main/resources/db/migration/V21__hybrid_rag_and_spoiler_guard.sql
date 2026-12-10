CREATE EXTENSION IF NOT EXISTS pg_trgm;

ALTER TABLE book_chunks
    ADD COLUMN section_role VARCHAR(16) NOT NULL DEFAULT 'BODY',
    ADD CONSTRAINT ck_book_chunks_section_role
        CHECK (section_role IN ('FRONT_MATTER', 'BODY', 'BACK_MATTER'));

COMMENT ON COLUMN book_chunks.section_role IS
    'Structural section role (FRONT_MATTER, BODY, BACK_MATTER) used to prevent preface/afterword spoiler leaks';

CREATE INDEX idx_book_chunks_content_trgm
    ON book_chunks USING gin (content gin_trgm_ops);

CREATE INDEX idx_book_chunks_embedding_hnsw
    ON book_chunks USING hnsw (embedding vector_cosine_ops);

CREATE INDEX idx_reading_notes_quote_trgm
    ON reading_notes USING gin (quote gin_trgm_ops);

CREATE INDEX idx_reading_notes_content_trgm
    ON reading_notes USING gin (content gin_trgm_ops);

CREATE INDEX idx_reading_reflections_content_trgm
    ON reading_reflections USING gin (content gin_trgm_ops);
