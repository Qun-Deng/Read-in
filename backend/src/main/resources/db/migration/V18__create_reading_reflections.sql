-- 读后札记: a reader's own reflection on a chapter (spine_index set) or the whole book (NULL).
CREATE TABLE reading_reflections (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    book_id BIGINT NOT NULL,
    spine_index INTEGER,
    chapter_title VARCHAR(255),
    content TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_reading_reflections_id_user UNIQUE (id, user_id),
    CONSTRAINT fk_reading_reflections_book
        FOREIGN KEY (book_id, user_id) REFERENCES books (id, user_id) ON DELETE CASCADE,
    CONSTRAINT ck_reading_reflections_spine CHECK (spine_index IS NULL OR spine_index >= 0),
    CONSTRAINT ck_reading_reflections_content
        CHECK (btrim(content) <> '' AND char_length(content) <= 10000)
);

CREATE INDEX idx_reading_reflections_user_created
    ON reading_reflections (user_id, created_at DESC, id DESC);
CREATE INDEX idx_reading_reflections_user_book
    ON reading_reflections (user_id, book_id, created_at DESC, id DESC);
