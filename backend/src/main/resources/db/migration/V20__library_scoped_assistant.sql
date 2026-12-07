-- 伴读助手: conversations about the whole library reuse the chat tables.
ALTER TABLE chat_sessions ALTER COLUMN book_id DROP NOT NULL;
ALTER TABLE chat_sessions ADD COLUMN scope VARCHAR(16) NOT NULL DEFAULT 'BOOK';
ALTER TABLE chat_sessions ADD CONSTRAINT ck_chat_sessions_scope CHECK (
    (scope = 'BOOK' AND book_id IS NOT NULL) OR (scope = 'LIBRARY' AND book_id IS NULL)
);
CREATE INDEX idx_chat_sessions_user_scope_updated
    ON chat_sessions (user_id, scope, updated_at DESC, id DESC);

-- Proposed actions shown under an answer, e.g. a reading-plan change awaiting confirmation.
ALTER TABLE chat_messages ADD COLUMN actions JSONB;

-- Library answers cite notes [N1], reflections [R1] and passages [C1].
ALTER TABLE chat_message_citations ALTER COLUMN chunk_id DROP NOT NULL;
ALTER TABLE chat_message_citations ADD COLUMN note_id BIGINT;
ALTER TABLE chat_message_citations ADD COLUMN reflection_id BIGINT;
ALTER TABLE chat_message_citations ADD CONSTRAINT fk_chat_citations_note_user
    FOREIGN KEY (note_id, user_id) REFERENCES reading_notes (id, user_id) ON DELETE CASCADE;
ALTER TABLE chat_message_citations ADD CONSTRAINT fk_chat_citations_reflection_user
    FOREIGN KEY (reflection_id, user_id) REFERENCES reading_reflections (id, user_id) ON DELETE CASCADE;
ALTER TABLE chat_message_citations DROP CONSTRAINT ck_chat_citations_label;
ALTER TABLE chat_message_citations ADD CONSTRAINT ck_chat_citations_label
    CHECK (citation_label ~ '^[CNR][1-9][0-9]{0,3}$');
ALTER TABLE chat_message_citations ADD CONSTRAINT ck_chat_citations_target
    CHECK (num_nonnulls(chunk_id, note_id, reflection_id) = 1);
