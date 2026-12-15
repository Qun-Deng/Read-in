-- Keep references, never another copy of a reader's excerpt or model response.
CREATE TABLE reflection_origins (
    reflection_id bigint PRIMARY KEY,
    user_id bigint NOT NULL,
    request_id uuid NOT NULL,
    save_id uuid,
    UNIQUE (user_id, save_id),
    FOREIGN KEY (reflection_id, user_id) REFERENCES reading_reflections(id, user_id) ON DELETE CASCADE
);

-- Deliberately retain the position of a missing citation, not its contents.
CREATE TABLE reflection_sources (
    reflection_id bigint REFERENCES reflection_origins ON DELETE CASCADE,
    citation_id bigint NOT NULL,
    PRIMARY KEY (reflection_id, citation_id)
);
