-- Phase 1.1: PGroonga CJK-native full-text search indexes (enabled automatically when PGroonga is installed)
-- plus spine/chunk lookup index supporting ReadingPositionResolver and first-mention queries.

CREATE INDEX IF NOT EXISTS idx_book_chunks_user_book_spine_chunk
    ON book_chunks (user_id, book_id, (anchor_json ->> 'spineIndex'), chunk_index);

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_available_extensions WHERE name = 'pgroonga') THEN
        CREATE EXTENSION IF NOT EXISTS pgroonga;

        CREATE INDEX IF NOT EXISTS idx_book_chunks_content_pgroonga
            ON book_chunks USING pgroonga (content);

        CREATE INDEX IF NOT EXISTS idx_reading_notes_quote_pgroonga
            ON reading_notes USING pgroonga (quote);

        CREATE INDEX IF NOT EXISTS idx_reading_notes_content_pgroonga
            ON reading_notes USING pgroonga (content);

        CREATE INDEX IF NOT EXISTS idx_reading_reflections_content_pgroonga
            ON reading_reflections USING pgroonga (content);
    END IF;
END $$;
