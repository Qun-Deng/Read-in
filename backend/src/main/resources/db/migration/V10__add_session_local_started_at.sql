ALTER TABLE reading_sessions
    ADD COLUMN local_started_at TIMESTAMP;

COMMENT ON COLUMN reading_sessions.local_started_at IS
    'Session start in the client offset when reported; NULL for legacy or unknown offsets';
