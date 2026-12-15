ALTER TABLE reader_memories DROP CONSTRAINT ck_reader_memories_status;
ALTER TABLE reader_memories ADD CONSTRAINT ck_reader_memories_status
    CHECK (status IN ('ACTIVE', 'DISABLED', 'FORGOTTEN'));

-- Treat all previously hand-edited briefs conservatively.
ALTER TABLE reader_memory_briefs ADD COLUMN manual boolean NOT NULL DEFAULT false;
UPDATE reader_memory_briefs SET manual=true WHERE user_edited_at IS NOT NULL;
