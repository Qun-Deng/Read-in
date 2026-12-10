-- GraphRAG community detection results: thematic clusters of concepts across books and their cached summaries.
CREATE TABLE knowledge_communities (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    community_index INTEGER NOT NULL,
    title VARCHAR(120) NOT NULL,
    summary TEXT NOT NULL,
    concept_count INTEGER NOT NULL DEFAULT 0,
    book_count INTEGER NOT NULL DEFAULT 0,
    modularity_score NUMERIC(6, 4) NOT NULL DEFAULT 0,
    fingerprint CHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_knowledge_communities_id_user UNIQUE (id, user_id),
    CONSTRAINT uk_knowledge_communities_user_index UNIQUE (user_id, community_index),
    CONSTRAINT ck_knowledge_communities_title CHECK (btrim(title) <> ''),
    CONSTRAINT ck_knowledge_communities_summary CHECK (btrim(summary) <> '' AND char_length(summary) <= 4000),
    CONSTRAINT ck_knowledge_communities_counts CHECK (concept_count >= 0 AND book_count >= 0)
);

CREATE INDEX idx_knowledge_communities_user_rank
    ON knowledge_communities (user_id, book_count DESC, concept_count DESC, id ASC);

CREATE TABLE knowledge_community_members (
    community_id BIGINT NOT NULL,
    concept_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    centrality NUMERIC(8, 4) NOT NULL DEFAULT 0,
    PRIMARY KEY (community_id, concept_id),
    CONSTRAINT uk_knowledge_community_members_concept UNIQUE (user_id, concept_id),
    CONSTRAINT fk_knowledge_community_members_community
        FOREIGN KEY (community_id, user_id) REFERENCES knowledge_communities (id, user_id) ON DELETE CASCADE,
    CONSTRAINT fk_knowledge_community_members_concept
        FOREIGN KEY (concept_id, user_id) REFERENCES knowledge_concepts (id, user_id) ON DELETE CASCADE
);

CREATE INDEX idx_knowledge_community_members_user_community
    ON knowledge_community_members (user_id, community_id, centrality DESC);

COMMENT ON TABLE knowledge_communities IS 'Louvain-detected cross-book concept communities with cached GraphRAG summaries';
COMMENT ON TABLE knowledge_community_members IS 'Membership of knowledge_concepts inside a detected theme community';
