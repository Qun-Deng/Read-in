CREATE TABLE reader_profiles (
    user_id BIGINT PRIMARY KEY,
    version BIGINT NOT NULL DEFAULT 0,
    last_refresh_request_id UUID,
    refreshing_since TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_reader_profiles_user
        FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT ck_reader_profiles_version CHECK (version >= 0)
);

CREATE TABLE profile_facets (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    facet_type VARCHAR(32) NOT NULL,
    facet_value VARCHAR(200) NOT NULL,
    normalized_value VARCHAR(200) NOT NULL,
    stance VARCHAR(16) NOT NULL,
    origin VARCHAR(16) NOT NULL,
    confidence NUMERIC(4, 3),
    statement VARCHAR(2000),
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    last_observed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_profile_facets_profile
        FOREIGN KEY (user_id) REFERENCES reader_profiles (user_id) ON DELETE CASCADE,
    CONSTRAINT uk_profile_facets_identity
        UNIQUE (user_id, origin, facet_type, normalized_value, stance),
    CONSTRAINT ck_profile_facets_type CHECK (facet_type IN (
        'TOPIC', 'GENRE', 'AUTHOR', 'LANGUAGE', 'GOAL',
        'READING_WINDOW', 'SESSION_LENGTH', 'ENGAGEMENT', 'REFLECTION_STYLE'
    )),
    CONSTRAINT ck_profile_facets_value CHECK (btrim(facet_value) <> ''),
    CONSTRAINT ck_profile_facets_normalized CHECK (btrim(normalized_value) <> ''),
    CONSTRAINT ck_profile_facets_stance CHECK (stance IN ('LIKE', 'DISLIKE', 'NEUTRAL')),
    CONSTRAINT ck_profile_facets_origin CHECK (origin IN ('EXPLICIT', 'INFERRED')),
    CONSTRAINT ck_profile_facets_status CHECK (status IN ('ACTIVE', 'RETIRED')),
    CONSTRAINT ck_profile_facets_confidence
        CHECK (confidence IS NULL OR confidence BETWEEN 0 AND 1),
    CONSTRAINT ck_profile_facets_origin_fields CHECK (
        (origin = 'EXPLICIT' AND confidence IS NULL AND statement IS NULL)
        OR
        (origin = 'INFERRED' AND confidence IS NOT NULL AND statement IS NOT NULL)
    )
);

CREATE INDEX idx_profile_facets_user_origin_status
    ON profile_facets (user_id, origin, status, updated_at DESC, id DESC);

COMMENT ON TABLE reader_profiles IS 'Versioned semantic reader profile root';
COMMENT ON TABLE profile_facets IS 'Explicit and evidence-backed inferred reader facets';
COMMENT ON COLUMN profile_facets.origin IS 'EXPLICIT user preference or INFERRED evidence-backed facet';
COMMENT ON COLUMN profile_facets.normalized_value IS 'Whitespace-normalized lower-case value used for idempotency';
COMMENT ON COLUMN profile_facets.statement IS 'Generated readable statement for inferred facets only';
