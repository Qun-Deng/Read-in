-- References only: the quoted evidence lives in chat_message_citations.
ALTER TABLE chat_messages ADD COLUMN reading_link jsonb;
ALTER TABLE chat_sessions ADD COLUMN reading_link_closed boolean NOT NULL DEFAULT false;
