ALTER TABLE reading_notes
    DROP CONSTRAINT ck_reading_notes_color,
    ADD CONSTRAINT ck_reading_notes_color
        CHECK (color IN ('YELLOW', 'BLUE', 'GREEN', 'RED', 'PURPLE', 'GRAY'));
