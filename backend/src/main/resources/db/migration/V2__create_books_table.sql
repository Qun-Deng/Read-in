CREATE TABLE books (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    title VARCHAR(255) NOT NULL,
    original_filename VARCHAR(255) NOT NULL,
    object_key VARCHAR(512) NOT NULL,
    file_hash CHAR(64) NOT NULL,
    file_size BIGINT NOT NULL,
    content_type VARCHAR(100) NOT NULL DEFAULT 'application/epub+zip',
    reading_status VARCHAR(16) NOT NULL DEFAULT 'UNREAD',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_books_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT,
    CONSTRAINT uk_books_user_file_hash UNIQUE (user_id, file_hash),
    CONSTRAINT uk_books_object_key UNIQUE (object_key),
    CONSTRAINT ck_books_title CHECK (btrim(title) <> ''),
    CONSTRAINT ck_books_original_filename CHECK (btrim(original_filename) <> ''),
    CONSTRAINT ck_books_object_key CHECK (btrim(object_key) <> ''),
    CONSTRAINT ck_books_file_hash CHECK (file_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_books_file_size CHECK (file_size > 0),
    CONSTRAINT ck_books_reading_status CHECK (reading_status IN ('UNREAD', 'READING', 'FINISHED'))
);

CREATE INDEX idx_books_user_created ON books (user_id, created_at DESC, id DESC);
CREATE INDEX idx_books_user_status_created ON books (user_id, reading_status, created_at DESC, id DESC);

COMMENT ON TABLE books IS 'User-owned book metadata; file content is stored in object storage';
COMMENT ON COLUMN books.id IS 'Unique book identifier';
COMMENT ON COLUMN books.user_id IS 'Owner; application must obtain this ID from the authenticated user context';
COMMENT ON COLUMN books.title IS 'Book title used for bookshelf display and search';
COMMENT ON COLUMN books.original_filename IS 'Original upload filename; never used as the storage key or deduplication key';
COMMENT ON COLUMN books.object_key IS 'Unique object storage key; each book owns its object, not a presigned URL';
COMMENT ON COLUMN books.file_hash IS 'Lowercase SHA-256 hex digest of the original uploaded bytes';
COMMENT ON COLUMN books.file_size IS 'File size in bytes; upload size limits are enforced by the application';
COMMENT ON COLUMN books.content_type IS 'Validated media type, initially application/epub+zip';
COMMENT ON COLUMN books.reading_status IS 'UNREAD, READING or FINISHED';
COMMENT ON COLUMN books.created_at IS 'Book creation time';
COMMENT ON COLUMN books.updated_at IS 'Last metadata update time; maintained by the application';
