-- Allow storing parsed book chunks in lexical-only mode (PGroonga / pg_trgm)
-- when an embedding endpoint is unavailable or not configured, so reading plans
-- and the in-reader companion still work without vector embeddings.

ALTER TABLE book_chunks
    ALTER COLUMN embedding DROP NOT NULL;
