CREATE TABLE reading_notes (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    book_id BIGINT NOT NULL,
    cfi VARCHAR(2048),
    quote TEXT,
    content TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_reading_notes_book_user
        FOREIGN KEY (book_id, user_id) REFERENCES books (id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_reading_notes_cfi CHECK (cfi IS NULL OR btrim(cfi) <> ''),
    CONSTRAINT ck_reading_notes_quote CHECK (quote IS NULL OR btrim(quote) <> ''),
    CONSTRAINT ck_reading_notes_content CHECK (btrim(content) <> ''),
    CONSTRAINT ck_reading_notes_content_length CHECK (char_length(content) <= 10000),
    CONSTRAINT ck_reading_notes_quote_length CHECK (quote IS NULL OR char_length(quote) <= 10000)
);

CREATE INDEX idx_reading_notes_user_book_created
    ON reading_notes (user_id, book_id, created_at DESC, id DESC);

COMMENT ON TABLE reading_notes IS 'Private user notes attached to owned books';
COMMENT ON COLUMN reading_notes.cfi IS 'Optional EPUB Canonical Fragment Identifier';
COMMENT ON COLUMN reading_notes.quote IS 'Optional source text excerpt';
COMMENT ON COLUMN reading_notes.content IS 'User-authored note content';
COMMENT ON COLUMN reading_notes.updated_at IS 'Last note edit time';
