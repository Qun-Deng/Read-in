-- Allow 伴读助手 (and future chat) sessions to store an auto-generated or user-edited title.
ALTER TABLE chat_sessions ADD COLUMN title VARCHAR(100);
ALTER TABLE chat_sessions ADD CONSTRAINT ck_chat_sessions_title
    CHECK (title IS NULL OR (btrim(title) <> '' AND char_length(title) <= 100));

COMMENT ON COLUMN chat_sessions.title IS 'Optional concise session title (auto-generated after first turn or manually renamed)';
