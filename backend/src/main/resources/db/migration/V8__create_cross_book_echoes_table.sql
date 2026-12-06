ALTER TABLE reading_notes
    ADD CONSTRAINT uk_reading_notes_id_user UNIQUE (id, user_id);

CREATE TABLE cross_book_echoes (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    source_note_id BIGINT NOT NULL,
    source_book_id BIGINT NOT NULL,
    candidate_type VARCHAR(16) NOT NULL,
    candidate_note_id BIGINT,
    candidate_chunk_id BIGINT,
    relation_type VARCHAR(16) NOT NULL,
    explanation TEXT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    dedup_key CHAR(64) NOT NULL,
    ignored_until TIMESTAMPTZ,
    saved_at TIMESTAMPTZ,
    ignored_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_cross_book_echoes_dedup UNIQUE (user_id, dedup_key),
    CONSTRAINT fk_cross_book_echoes_source_note
        FOREIGN KEY (source_note_id, user_id) REFERENCES reading_notes (id, user_id) ON DELETE CASCADE,
    CONSTRAINT fk_cross_book_echoes_candidate_note
        FOREIGN KEY (candidate_note_id, user_id) REFERENCES reading_notes (id, user_id) ON DELETE CASCADE,
    CONSTRAINT fk_cross_book_echoes_candidate_chunk
        FOREIGN KEY (candidate_chunk_id, user_id) REFERENCES book_chunks (id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_cross_book_echoes_candidate CHECK (
        (candidate_type = 'NOTE' AND candidate_note_id IS NOT NULL AND candidate_chunk_id IS NULL)
        OR (candidate_type = 'CHUNK' AND candidate_chunk_id IS NOT NULL AND candidate_note_id IS NULL)
    ),
    CONSTRAINT ck_cross_book_echoes_relation
        CHECK (relation_type IN ('COMPLEMENT', 'CONTRAST', 'EXTENDS')),
    CONSTRAINT ck_cross_book_echoes_status
        CHECK (status IN ('PENDING', 'SAVED', 'IGNORED')),
    CONSTRAINT ck_cross_book_echoes_explanation CHECK (btrim(explanation) <> '')
);

CREATE INDEX idx_cross_book_echoes_user_book_status
    ON cross_book_echoes (user_id, source_book_id, status, created_at DESC, id DESC);

COMMENT ON TABLE cross_book_echoes IS 'Cross-book evidence suggestions awaiting user review';
COMMENT ON COLUMN cross_book_echoes.dedup_key IS 'SHA-256 of source note and candidate identity to suppress duplicates';
COMMENT ON COLUMN cross_book_echoes.ignored_until IS 'Cooldown end for an ignored suggestion';
