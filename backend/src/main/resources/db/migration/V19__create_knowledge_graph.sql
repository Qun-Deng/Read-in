-- Knowledge graph (互文图谱). Nodes are assembled at query time from books, chapters,
-- notes, reflections and concepts; these tables hold what cannot be derived.

-- A note or reflection that has been (or will be) indexed for concepts.
CREATE TABLE knowledge_sources (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    book_id BIGINT NOT NULL,
    source_type VARCHAR(16) NOT NULL,
    note_id BIGINT,
    reflection_id BIGINT,
    content_hash CHAR(64),
    indexed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_knowledge_sources_id_user UNIQUE (id, user_id),
    CONSTRAINT uk_knowledge_sources_note UNIQUE (note_id),
    CONSTRAINT uk_knowledge_sources_reflection UNIQUE (reflection_id),
    CONSTRAINT fk_knowledge_sources_book
        FOREIGN KEY (book_id, user_id) REFERENCES books (id, user_id) ON DELETE CASCADE,
    CONSTRAINT fk_knowledge_sources_note
        FOREIGN KEY (note_id, user_id) REFERENCES reading_notes (id, user_id) ON DELETE CASCADE,
    CONSTRAINT fk_knowledge_sources_reflection
        FOREIGN KEY (reflection_id, user_id) REFERENCES reading_reflections (id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_knowledge_sources_type CHECK (
        (source_type = 'NOTE' AND note_id IS NOT NULL AND reflection_id IS NULL)
        OR (source_type = 'REFLECTION' AND reflection_id IS NOT NULL AND note_id IS NULL)
    )
);
CREATE INDEX idx_knowledge_sources_user_book ON knowledge_sources (user_id, book_id);

-- A concept a reader keeps returning to, merged across synonyms per reader.
CREATE TABLE knowledge_concepts (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    name VARCHAR(64) NOT NULL,
    normalized_name VARCHAR(64) NOT NULL,
    embedding vector(1536),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_knowledge_concepts_id_user UNIQUE (id, user_id),
    CONSTRAINT uk_knowledge_concepts_name UNIQUE (user_id, normalized_name),
    CONSTRAINT ck_knowledge_concepts_name CHECK (btrim(name) <> '' AND btrim(normalized_name) <> '')
);

CREATE TABLE knowledge_mentions (
    source_id BIGINT NOT NULL,
    concept_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    PRIMARY KEY (source_id, concept_id),
    CONSTRAINT fk_knowledge_mentions_source
        FOREIGN KEY (source_id, user_id) REFERENCES knowledge_sources (id, user_id) ON DELETE CASCADE,
    CONSTRAINT fk_knowledge_mentions_concept
        FOREIGN KEY (concept_id, user_id) REFERENCES knowledge_concepts (id, user_id) ON DELETE CASCADE
);
CREATE INDEX idx_knowledge_mentions_concept ON knowledge_mentions (concept_id);

-- A judged relation from one note to another note (same or other book) or a book passage.
-- Accepted automatically above a confidence threshold; removed_at marks a reader's deletion,
-- which also stops the same pair being suggested again.
CREATE TABLE knowledge_links (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    source_note_id BIGINT NOT NULL,
    source_book_id BIGINT NOT NULL,
    target_type VARCHAR(16) NOT NULL,
    target_note_id BIGINT,
    target_chunk_id BIGINT,
    target_book_id BIGINT NOT NULL,
    relation_type VARCHAR(16) NOT NULL,
    explanation TEXT NOT NULL,
    confidence NUMERIC(4, 3),
    origin VARCHAR(16) NOT NULL,
    dedup_key CHAR(64) NOT NULL,
    removed_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_knowledge_links_dedup UNIQUE (user_id, dedup_key),
    CONSTRAINT fk_knowledge_links_source_note
        FOREIGN KEY (source_note_id, user_id) REFERENCES reading_notes (id, user_id) ON DELETE CASCADE,
    CONSTRAINT fk_knowledge_links_target_note
        FOREIGN KEY (target_note_id, user_id) REFERENCES reading_notes (id, user_id) ON DELETE CASCADE,
    CONSTRAINT fk_knowledge_links_target_chunk
        FOREIGN KEY (target_chunk_id, user_id) REFERENCES book_chunks (id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_knowledge_links_target CHECK (
        (target_type = 'NOTE' AND target_note_id IS NOT NULL AND target_chunk_id IS NULL)
        OR (target_type = 'CHUNK' AND target_chunk_id IS NOT NULL AND target_note_id IS NULL)
    ),
    CONSTRAINT ck_knowledge_links_relation CHECK (relation_type IN ('COMPLEMENT', 'CONTRAST', 'EXTENDS')),
    CONSTRAINT ck_knowledge_links_origin CHECK (origin IN ('AUTO', 'MIGRATED')),
    CONSTRAINT ck_knowledge_links_confidence CHECK (confidence IS NULL OR (confidence >= 0 AND confidence <= 1)),
    CONSTRAINT ck_knowledge_links_explanation CHECK (btrim(explanation) <> '')
);
CREATE INDEX idx_knowledge_links_user_active ON knowledge_links (user_id, source_book_id, target_book_id)
    WHERE removed_at IS NULL;

-- Carry existing 跨书回声 over: saved and pending ones become links,
-- ignored ones become removed links so they are not suggested again.
INSERT INTO knowledge_links (
    user_id, source_note_id, source_book_id, target_type, target_note_id, target_chunk_id,
    target_book_id, relation_type, explanation, confidence, origin, dedup_key, removed_at,
    created_at, updated_at)
SELECT e.user_id, e.source_note_id, e.source_book_id, e.candidate_type, e.candidate_note_id,
       e.candidate_chunk_id, COALESCE(n.book_id, c.book_id), e.relation_type, e.explanation,
       NULL, 'MIGRATED', e.dedup_key,
       CASE WHEN e.status = 'IGNORED' THEN COALESCE(e.ignored_at, e.updated_at) END,
       e.created_at, e.updated_at
FROM cross_book_echoes e
LEFT JOIN reading_notes n ON n.id = e.candidate_note_id
LEFT JOIN book_chunks c ON c.id = e.candidate_chunk_id
WHERE COALESCE(n.book_id, c.book_id) IS NOT NULL;

-- Every existing note and reflection is queued for concept indexing (indexed_at NULL).
INSERT INTO knowledge_sources (user_id, book_id, source_type, note_id)
SELECT user_id, book_id, 'NOTE', id FROM reading_notes;
INSERT INTO knowledge_sources (user_id, book_id, source_type, reflection_id)
SELECT user_id, book_id, 'REFLECTION', id FROM reading_reflections;
