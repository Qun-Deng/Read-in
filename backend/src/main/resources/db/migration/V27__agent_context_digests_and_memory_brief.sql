-- Phase 1.1: L1 lazy chapter digests, editable MEMORY.md reader brief, message scope metadata,
-- and non-destructive temporal validity columns on episodic reader memories.

CREATE TABLE book_chapter_digests (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    book_id BIGINT NOT NULL,
    spine_index INTEGER NOT NULL,
    chapter_title VARCHAR(255),
    section_role VARCHAR(16) NOT NULL DEFAULT 'BODY',
    content_hash CHAR(64) NOT NULL,
    summary TEXT NOT NULL,
    key_entities TEXT[] NOT NULL DEFAULT '{}',
    char_count INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_book_chapter_digests_user_book_spine UNIQUE (user_id, book_id, spine_index),
    CONSTRAINT fk_book_chapter_digests_book
        FOREIGN KEY (book_id, user_id) REFERENCES books (id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_book_chapter_digests_spine CHECK (spine_index >= 1),
    CONSTRAINT ck_book_chapter_digests_role
        CHECK (section_role IN ('FRONT_MATTER', 'BODY', 'BACK_MATTER')),
    CONSTRAINT ck_book_chapter_digests_summary
        CHECK (btrim(summary) <> '' AND char_length(summary) <= 2000),
    CONSTRAINT ck_book_chapter_digests_chars CHECK (char_count >= 0)
);

CREATE INDEX idx_book_chapter_digests_lookup
    ON book_chapter_digests (user_id, book_id, spine_index);

COMMENT ON TABLE book_chapter_digests IS
    'Lazy-generated L1 chapter synopses cached by chapter content hash for spoiler-safe outline navigation';

CREATE TABLE reader_memory_briefs (
    user_id BIGINT PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    version BIGINT NOT NULL DEFAULT 1,
    content_md TEXT NOT NULL DEFAULT '',
    token_count INTEGER NOT NULL DEFAULT 0,
    user_edited_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_reader_memory_briefs_version CHECK (version >= 1),
    CONSTRAINT ck_reader_memory_briefs_tokens CHECK (token_count >= 0),
    CONSTRAINT ck_reader_memory_briefs_length CHECK (char_length(content_md) <= 12000)
);

COMMENT ON TABLE reader_memory_briefs IS
    'Versioned, reader-editable MEMORY.md brief locked into the agent prompt prefix for KV-cache reuse';

ALTER TABLE chat_messages
    ADD COLUMN scope_level VARCHAR(16),
    ADD COLUMN spoiler_guard BOOLEAN,
    ADD COLUMN selection_quote TEXT,
    ADD CONSTRAINT ck_chat_messages_scope_level
        CHECK (scope_level IS NULL OR scope_level IN ('SELECTION', 'CHAPTER', 'READ_SO_FAR', 'WHOLE_BOOK', 'LIBRARY')),
    ADD CONSTRAINT ck_chat_messages_selection_quote
        CHECK (selection_quote IS NULL OR char_length(selection_quote) <= 2000);

ALTER TABLE reader_memories
    ADD COLUMN valid_until TIMESTAMPTZ,
    ADD COLUMN superseded_by BIGINT REFERENCES reader_memories (id) ON DELETE SET NULL;

CREATE INDEX idx_reader_memories_active_books
    ON reader_memories USING gin (book_ids)
    WHERE status = 'ACTIVE' AND valid_until IS NULL;
