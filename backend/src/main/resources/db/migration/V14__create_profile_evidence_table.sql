ALTER TABLE profile_facets
    ADD CONSTRAINT uk_profile_facets_id_user UNIQUE (id, user_id);

CREATE TABLE profile_evidence (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    facet_id BIGINT NOT NULL,
    evidence_type VARCHAR(32) NOT NULL,
    source_id BIGINT NOT NULL,
    book_id BIGINT,
    label VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_profile_evidence_facet
        FOREIGN KEY (facet_id, user_id) REFERENCES profile_facets (id, user_id) ON DELETE CASCADE,
    CONSTRAINT fk_profile_evidence_book
        FOREIGN KEY (book_id, user_id) REFERENCES books (id, user_id) ON DELETE CASCADE,
    CONSTRAINT uk_profile_evidence_source
        UNIQUE (facet_id, evidence_type, source_id),
    CONSTRAINT ck_profile_evidence_type CHECK (evidence_type IN (
        'READING_SESSION', 'BOOK', 'NOTE', 'SAVED_ECHO'
    )),
    CONSTRAINT ck_profile_evidence_source CHECK (source_id > 0),
    CONSTRAINT ck_profile_evidence_label CHECK (
        btrim(label) <> '' AND char_length(label) <= 255
    )
);

CREATE INDEX idx_profile_evidence_user_facet
    ON profile_evidence (user_id, facet_id);

COMMENT ON TABLE profile_evidence IS 'Source references supporting inferred reader profile facets';
COMMENT ON COLUMN profile_evidence.source_id IS 'Domain row ID validated against the current evidence bundle';
COMMENT ON COLUMN profile_evidence.label IS 'Short source label; never the full note or book passage';
