ALTER TABLE reading_progress
    ADD COLUMN spine_index INTEGER,
    ADD CONSTRAINT ck_reading_progress_spine_index
        CHECK (spine_index IS NULL OR spine_index > 0);

COMMENT ON COLUMN reading_progress.spine_index
    IS 'One-based EPUB spine index of the latest reading position';
