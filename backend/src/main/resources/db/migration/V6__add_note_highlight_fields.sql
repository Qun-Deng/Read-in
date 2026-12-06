ALTER TABLE reading_notes
    ALTER COLUMN content DROP NOT NULL,
    ADD COLUMN color VARCHAR(16) NOT NULL DEFAULT 'YELLOW',
    ADD COLUMN chapter_title VARCHAR(255);

ALTER TABLE reading_notes
    DROP CONSTRAINT ck_reading_notes_content,
    ADD CONSTRAINT ck_reading_notes_content
        CHECK (content IS NULL OR btrim(content) <> ''),
    ADD CONSTRAINT ck_reading_notes_color
        CHECK (color IN ('YELLOW', 'BLUE', 'GREEN', 'RED')),
    ADD CONSTRAINT ck_reading_notes_chapter_title
        CHECK (chapter_title IS NULL OR (btrim(chapter_title) <> '' AND char_length(chapter_title) <= 255));

COMMENT ON COLUMN reading_notes.color IS 'Semantic highlight color';
COMMENT ON COLUMN reading_notes.chapter_title IS 'EPUB chapter title captured when the highlight was created';
